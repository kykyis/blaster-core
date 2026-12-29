package io.blaster.http.netty.internal.exchange;

import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.internal.connection.AddressLookup;
import io.blaster.http.netty.internal.connection.ChannelConnector;
import io.blaster.http.netty.internal.wire.ReadFailure;
import io.blaster.http.netty.internal.wire.RequestWriter;
import io.blaster.http.netty.internal.wire.ResponseReader;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.response.RawResponse;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ConnectTimeoutException;
import io.netty.channel.EventLoop;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.NetUtil;
import io.netty.util.concurrent.Future;

import static io.blaster.http.transport.TransportFailure.Reason.*;

public final class HttpExchange {
    private final EventLoop loop;
    private final OriginPool pool;
    private final HttpRequestSpec request;
    private final ExchangeContext context;
    private final AddressLookup lookup;
    private final ChannelConnector connector;
    private final long connectTimeoutNanos;
    private final long deadline;
    private final long tlsTimeoutNanos;
    private final SslContext tls;
    private final int responseLimit;
    private final CompletableFuture<ExchangeResult> result = new CompletableFuture<>();
    private final Executor publisher;
    private final ExchangeHandle handle;
    private final AtomicBoolean settled = new AtomicBoolean();

    private TransportFailure.Phase phase = TransportFailure.Phase.ACQUIRE;
    private ScheduledFuture<?> connectTimer;
    private ScheduledFuture<?> deadlineTimer;
    private ScheduledFuture<?> tlsTimer;
    private Future<InetSocketAddress> resolving;
    private Channel channel;
    private ResponseReader reader;
    private boolean requestKeepAlive;
    private boolean borrowedChannel;
    private boolean attempted;
    private boolean finished;

    public HttpExchange(OriginPool pool, HttpRequestSpec request, ExchangeContext context,
            AddressLookup lookup, ChannelConnector connector, NettyHttpSettings settings, SslContext tls,
            Executor publisher, Consumer<HttpExchange> onTerminal) {
        this.pool = pool;
        this.loop = pool.loop();
        this.request = request;
        this.context = context;
        this.lookup = lookup;
        this.connector = connector;
        this.tls = tls;
        this.publisher = publisher;

        this.responseLimit = settings.maxResponseBodyBytes();
        this.connectTimeoutNanos = settings.connectTimeout().toNanos();
        this.tlsTimeoutNanos = settings.tlsHandshakeTimeout().toNanos();

        var exchangeTimeout = settings.exchangeTimeout();
        var remaining = context.remainingBudget().orElse(exchangeTimeout);
        var budget = remaining.compareTo(exchangeTimeout) < 0 ? remaining : exchangeTimeout;
        this.deadline = now() + budget.toNanos();

        this.handle = new ExchangeHandle(result, () -> onLoop(() -> fail(CANCELLED, null)));
        handle.result().whenComplete((outcome, error) -> onTerminal.accept(this));
    }

    private ExchangeHandle handle() {
        return handle;
    }

    void queueFull() {
        fail(POOL_QUEUE_FULL, null);
    }

    public void shutdown() {
        onLoop(() -> fail(TRANSPORT_CLOSED, null));
    }

    public ExchangeHandle start() {
        onLoop(() -> {
            if (!mayProceed()) {
                return;
            }
            deadlineTimer = loop.schedule(() -> fail(TIMEOUT, null), Math.max(0, deadline - now()),
                    TimeUnit.NANOSECONDS);
            pool.acquire(this);
        });
        return handle();
    }

    void openConnection() {
        if (!mayProceed()) {
            return;
        }
        var origin = request.origin();
        var ip = NetUtil.createInetAddressFromIpAddressString(origin.host());
        if (ip != null) {
            connect(new InetSocketAddress(ip, origin.port()));
        } else {
            phase = TransportFailure.Phase.DNS;
            try {
                resolving = lookup.resolve(loop, origin);
                resolving.addListener(future -> onLoop(() -> resolved(future)));
            } catch (RuntimeException cause) {
                fail(DNS_FAILED, cause);
            }
        }
    }

    private void resolved(Future<?> future) {
        if (finished) {
            return;
        }

        if (future.isSuccess()) {
            connect(resolving.getNow());
        } else {
            fail(DNS_FAILED, future.cause());
        }
    }

    void borrow(Channel borrowed) {
        channel = borrowed;
        borrowedChannel = true;
        write(true);
    }

    private void connect(InetSocketAddress address) {
        if (!mayProceed()) {
            return;
        }
        phase = TransportFailure.Phase.CONNECT;
        long budget = Math.min(connectTimeoutNanos, Math.max(1, deadline - now()));
        long separateDeadline = now() + budget;
        long millis = TimeUnit.NANOSECONDS.toMillis(budget - 1) + 1;
        connectTimer = loop.schedule(() -> fail(CONNECT_TIMEOUT, null), budget, TimeUnit.NANOSECONDS);
        try {
            var connect = connector.connect(loop, address, new ChannelInitializer<SocketChannel>() {
                @Override
                protected void initChannel(SocketChannel socket) {
                    var origin = request.origin();
                    if (origin.scheme().equals("https")) {
                        var ssl = tls.newHandler(socket.alloc(), origin.host(), origin.port());
                        ssl.setHandshakeTimeoutMillis(0);
                        socket.pipeline().addLast(ssl);
                    }
                    socket.pipeline().addLast(ResponseReader.codec());
                    socket.pipeline().addLast(IdleGuard.NAME, new IdleGuard());
                }
            }, (int) Math.min(millis, Integer.MAX_VALUE));
            channel = connect.channel();
            pool.opened(this, channel);
            connect.addListener(connected -> onLoop(() -> connectionCompleted(connect, connected, separateDeadline)));
        } catch (RuntimeException cause) {
            fail(CONNECT_FAILED, cause);
        }
    }

    private void connectionCompleted(ChannelFuture connection, Future<?> outcome, long connectionDeadline) {
        connectTimer.cancel(false);

        if (finished) {
            connection.channel().close();
        } else if (now() - connectionDeadline >= 0) {
            fail(CONNECT_TIMEOUT, outcome.cause());
        } else if (outcome.isSuccess()) {
            connected();
        } else {
            fail(outcome.cause() instanceof ConnectTimeoutException ? CONNECT_TIMEOUT : CONNECT_FAILED,
                    outcome.cause());
        }
    }

    private void connected() {
        if (!request.origin().scheme().equals("https")) {
            write(false);
            return;
        }

        phase = TransportFailure.Phase.TLS;
        if (!mayProceed()) {
            return;
        }

        var ssl = channel.pipeline().get(SslHandler.class);
        if (ssl == null) {
            fail(TLS_HANDSHAKE_FAILED, new IllegalStateException("Missing TLS pipeline handler"));
            return;
        }

        long started = now();
        long budget = Math.min(tlsTimeoutNanos, Math.max(1, deadline - started));
        long handshakeDeadline = started + budget;
        tlsTimer = loop.schedule(() -> fail(TLS_HANDSHAKE_TIMEOUT, null), budget, TimeUnit.NANOSECONDS);

        ssl.handshakeFuture().addListener(handshake -> onLoop(() -> handshakeCompleted(handshake, handshakeDeadline)));
    }

    private void handshakeCompleted(Future<?> handshake, long handshakeDeadline) {
        if (finished) {
            return;
        }

        tlsTimer.cancel(false);
        if (now() - handshakeDeadline >= 0) {
            fail(TLS_HANDSHAKE_TIMEOUT, handshake.cause());
        } else if (handshake.isSuccess()) {
            write(false);
        } else {
            fail(TLS_HANDSHAKE_FAILED, handshake.cause());
        }
    }

    private void write(boolean borrowed) {
        if (!channel.isActive()) {
            if (borrowed) {
                pool.release(this, channel, false);
                channel = null;
                borrowedChannel = false;
                phase = TransportFailure.Phase.ACQUIRE;
                pool.acquire(this);
            } else {
                fail(CONNECT_FAILED, null);
            }
            return;
        }

        if (!mayProceed()) {
            return;
        }

        phase = TransportFailure.Phase.WRITE;
        FullHttpRequest outgoing;
        try {
            outgoing = RequestWriter.encode(request);
        } catch (RuntimeException cause) {
            fail(WRITE_FAILED, cause);
            return;
        }

        if (!mayProceed()) {
            outgoing.release();
            return;
        }

        requestKeepAlive = HttpUtil.isKeepAlive(outgoing);
        var activeReader = new ResponseReader(responseLimit);
        reader = activeReader;
        var pipeline = channel.pipeline();
        if (pipeline.context(IdleGuard.NAME) == null) {
            pipeline.addLast(reader);
        } else {
            pipeline.addBefore(IdleGuard.NAME, "active-http-reader", reader);
        }

        var rejected = pool.admitWrite(deadline, context.nanoTime(), context.attempts());
        if (rejected != null) {
            outgoing.release();
            fail(rejected, null);
            return;
        }

        attempted = true;
        var write = channel.writeAndFlush(outgoing);
        write.addListener(written -> onLoop(() -> writeCompleted(written)));
        activeReader.whenComplete((response, error) -> onLoop(() -> responseCompleted(response, error)));
    }

    private void writeCompleted(Future<?> written) {
        if (!written.isSuccess()) {
            fail(WRITE_FAILED, written.cause());
        } else if (!finished) {
            phase = TransportFailure.Phase.READ;
        }
    }

    private void responseCompleted(RawResponse response, Throwable error) {
        if (error == null) {
            finish(new ExchangeResult.Success(response));
        } else if (error instanceof ReadFailure failure) {
            finish(new ExchangeResult.Failed(new TransportFailure(failure.reason(), TransportFailure.Phase.READ,
                    failure.getCause(), failure.bodyLimit())));
        } else {
            fail(RESPONSE_INCOMPLETE, error);
        }
    }

    private void fail(TransportFailure.Reason reason, Throwable cause) {
        finish(new ExchangeResult.Failed(new TransportFailure(reason, phase, cause)));
    }

    private void finish(ExchangeResult outcome) {
        if (finished) {
            return;
        }
        if (now() - deadline >= 0) {
            outcome = new ExchangeResult.Failed(new TransportFailure(TIMEOUT, phase, null));
        }

        finished = true;
        if (deadlineTimer != null) {
            deadlineTimer.cancel(false);
        }
        if (connectTimer != null) {
            connectTimer.cancel(false);
        }
        if (tlsTimer != null) {
            tlsTimer.cancel(false);
        }
        if (resolving != null) {
            resolving.cancel(false);
        }

        boolean reusable = borrowedChannel && !attempted || outcome instanceof ExchangeResult.Success
                && requestKeepAlive && reader != null && reader.keepAlive();
        if (channel != null && reader != null && channel.pipeline().context(reader) != null) {
            channel.pipeline().remove(reader);
        }
        pool.release(this, channel, reusable);
        channel = null;
        reader = null;
        resolving = null;

        publish(outcome);
    }

    private void publish(ExchangeResult outcome) {
        if (settled.compareAndSet(false, true)) {
            Runnable publication = () -> result.complete(outcome);
            try {
                publisher.execute(publication);
            } catch (RejectedExecutionException rejection) {
                startPublicationFallback(publication, rejection);
            }
        }
    }

    private static void startPublicationFallback(Runnable publication, RejectedExecutionException rejection) {
        try {
            Thread.ofPlatform().daemon().name("blaster-http-publication-fallback").start(publication);
        } catch (RuntimeException | Error failure) {
            if (failure != rejection) {
                rejection.addSuppressed(failure);
            }
            throw rejection;
        }
    }

    public boolean isPublished() {
        return result.isDone() && handle.result().toCompletableFuture().isDone();
    }

    boolean mayProceed() {
        if (!finished) {
            if (now() - deadline >= 0) {
                fail(TIMEOUT, null);
            } else if (pool.isClosing()) {
                fail(TRANSPORT_CLOSED, null);
            }
        }
        return !finished;
    }

    private long now() {
        return context.nanoTime().getAsLong();
    }

    private void onLoop(Runnable task) {
        if (loop.inEventLoop()) {
            task.run();
            return;
        }
        try {
            loop.execute(task);
        } catch (RejectedExecutionException closed) {
            publish(new ExchangeResult.Failed(new TransportFailure(TRANSPORT_CLOSED,
                    TransportFailure.Phase.ACQUIRE, closed)));
        }
    }
}
