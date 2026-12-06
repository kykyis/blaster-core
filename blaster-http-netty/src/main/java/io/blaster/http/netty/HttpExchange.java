package io.blaster.http.netty;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import io.blaster.http.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ConnectTimeoutException;
import io.netty.channel.EventLoop;
import io.netty.channel.socket.SocketChannel;
import io.netty.util.NetUtil;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.Future;

import static io.blaster.http.transport.TransportFailure.Reason.*;

final class HttpExchange {
    private final EventLoop loop;
    private final HttpRequestSpec request;
    private final ExchangeContext context;
    private final AddressLookup lookup;
    private final ChannelConnector connector;
    private final long connectTimeoutNanos;
    private final CompletableFuture<ExchangeResult> result = new CompletableFuture<>();

    private TransportFailure.Phase phase = TransportFailure.Phase.ACQUIRE;
    private ScheduledFuture<?> connectTimer;
    private Future<InetSocketAddress> resolving;
    private Channel channel;
    private boolean finished;

    HttpExchange(EventLoop loop, HttpRequestSpec request, ExchangeContext context,
                 AddressLookup lookup, ChannelConnector connector, Duration connectTimeout) {
        this.loop = loop;
        this.request = request;
        this.context = context;
        this.lookup = lookup;
        this.connector = connector;
        this.connectTimeoutNanos = connectTimeout.toNanos();
    }

    ExchangeHandle handle() {
        return new ExchangeHandle(result, () -> onLoop(() -> fail(TRANSPORT_CLOSED, null)));
    }

    void shutdown() {
        onLoop(() -> fail(TRANSPORT_CLOSED, null));
    }

    void start() {
        onLoop(() -> {
            if (finished) {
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
                    resolving.addListener(future -> onLoop(() -> {
                        if (finished) {
                            return;
                        }
                        if (future.isSuccess()) {
                            connect(resolving.getNow());
                        } else {
                            fail(DNS_FAILED, future.cause());
                        }
                    }));
                } catch (RuntimeException cause) {
                    fail(DNS_FAILED, cause);
                }
            }
        });
    }

    private void connect(InetSocketAddress address) {
        phase = TransportFailure.Phase.CONNECT;
        long millis = TimeUnit.NANOSECONDS.toMillis(connectTimeoutNanos - 1) + 1;
        var reader = new ResponseReader();
        connectTimer = loop.schedule(() -> fail(CONNECT_TIMEOUT, null), connectTimeoutNanos, TimeUnit.NANOSECONDS);
        try {
            var connect = connector.connect(loop, address, new ChannelInitializer<SocketChannel>() {
                @Override
                protected void initChannel(SocketChannel socket) {
                    socket.pipeline().addLast(ResponseReader.codec(), reader);
                }
            }, (int) Math.min(millis, Integer.MAX_VALUE));
            channel = connect.channel();
            connect.addListener(connected -> onLoop(() -> {
                connectTimer.cancel(false);
                if (finished) {
                    connect.channel().close();
                } else if (connected.isSuccess()) {
                    write(reader);
                } else {
                    fail(connected.cause() instanceof ConnectTimeoutException ? CONNECT_TIMEOUT : CONNECT_FAILED,
                            connected.cause());
                }
            }));
        } catch (RuntimeException cause) {
            fail(CONNECT_FAILED, cause);
        }
    }

    private void write(ResponseReader reader) {
        phase = TransportFailure.Phase.WRITE;
        var outgoing = RequestWriter.encode(request);
        try {
            context.onAttempt().run();
        } catch (RuntimeException cause) {
            ReferenceCountUtil.release(outgoing);
            fail(WRITE_FAILED, cause);
            return;
        }
        var write = channel.writeAndFlush(outgoing);
        write.addListener(written -> onLoop(() -> {
            if (!written.isSuccess()) {
                fail(WRITE_FAILED, written.cause());
            } else if (!finished) {
                phase = TransportFailure.Phase.READ;
            }
        }));

        reader.result.whenComplete((response, error) -> onLoop(() -> {
            if (error == null) {
                finish(new ExchangeResult.Success(response));
            } else if (error instanceof ReadFailure failure) {
                fail(failure.reason(), failure.getCause());
            } else {
                fail(RESPONSE_INCOMPLETE, error);
            }
        }));
    }

    private void fail(TransportFailure.Reason reason, Throwable cause) {
        finish(new ExchangeResult.Failed(new TransportFailure(reason, phase, cause)));
    }

    private void finish(ExchangeResult outcome) {
        if (finished) {
            return;
        }
        finished = true;
        if (connectTimer != null) {
            connectTimer.cancel(false);
        }
        if (resolving != null) {
            resolving.cancel(false);
        }
        if (channel != null) {
            channel.close();
        }
        result.complete(outcome);
    }

    private void onLoop(Runnable task) {
        if (loop.inEventLoop()) {
            task.run();
            return;
        }
        try {
            loop.execute(task);
        } catch (RejectedExecutionException closed) {
            result.complete(new ExchangeResult.Failed(new TransportFailure(TRANSPORT_CLOSED,
                    TransportFailure.Phase.ACQUIRE, closed)));
        }
    }
}
