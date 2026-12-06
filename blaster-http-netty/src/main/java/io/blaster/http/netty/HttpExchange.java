package io.blaster.http.netty;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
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

import static io.blaster.http.transport.TransportFailure.Reason.*;

final class HttpExchange {
    private final EventLoop loop;
    private final HttpRequestSpec request;
    private final AddressLookup lookup;
    private final ChannelConnector connector;
    private final long connectTimeoutNanos;
    private ScheduledFuture<?> connectTimer;
    private final CompletableFuture<ExchangeResult> result = new CompletableFuture<>();
    private Channel channel;

    HttpExchange(EventLoop loop, HttpRequestSpec request, ExchangeContext context,
                 AddressLookup lookup, ChannelConnector connector, Duration connectTimeout) {
        this.loop = loop;
        this.request = request;
        this.lookup = lookup;
        this.connector = connector;
        this.connectTimeoutNanos = connectTimeout.toNanos();
    }

    ExchangeHandle handle() {
        return new ExchangeHandle(result, () -> loop.execute(() -> {
            if (channel != null) {
                channel.close();
            }
        }));
    }

    void start() {
        loop.execute(() -> {
            var origin = request.origin();
            var ip = NetUtil.createInetAddressFromIpAddressString(origin.host());
            if (ip != null) {
                connect(new InetSocketAddress(ip, origin.port()));
            } else {
                var resolved = lookup.resolve(loop, origin);
                resolved.addListener(future -> {
                    if (future.isSuccess()) {
                        connect(resolved.getNow());
                    } else {
                        fail(DNS_FAILED, TransportFailure.Phase.DNS, future.cause());
                    }
                });
            }
        });
    }

    private void connect(InetSocketAddress address) {
        long millis = TimeUnit.NANOSECONDS.toMillis(connectTimeoutNanos - 1) + 1;
        var reader = new ResponseReader();
        connectTimer = loop.schedule(() -> fail(CONNECT_TIMEOUT, TransportFailure.Phase.CONNECT, null),
                connectTimeoutNanos, TimeUnit.NANOSECONDS);
        var connect = connector.connect(loop, address, new ChannelInitializer<SocketChannel>() {
            @Override
            protected void initChannel(SocketChannel socket) {
                socket.pipeline().addLast(ResponseReader.codec(), reader);
            }
        }, (int) Math.min(millis, Integer.MAX_VALUE));
        channel = connect.channel();
        connect.addListener(connected -> {
            connectTimer.cancel(false);
            if (result.isDone()) {
                connect.channel().close();
            } else if (connected.isSuccess()) {
                write(reader);
            } else {
                var reason = connected.cause() instanceof ConnectTimeoutException ? CONNECT_TIMEOUT : CONNECT_FAILED;
                fail(reason, TransportFailure.Phase.CONNECT, connected.cause());
            }
        });
    }

    private void write(ResponseReader reader) {
        var write = channel.writeAndFlush(RequestWriter.encode(request));
        write.addListener(written -> {
            if (!written.isSuccess()) {
                fail(WRITE_FAILED, TransportFailure.Phase.WRITE, written.cause());
            }
        });
        reader.result.whenComplete((response, error) -> {
            if (error == null) {
                result.complete(new ExchangeResult.Success(response));
                channel.close();
            } else if (error instanceof ReadFailure failure) {
                fail(failure.reason(), TransportFailure.Phase.READ, failure.getCause());
            } else {
                fail(RESPONSE_INCOMPLETE, TransportFailure.Phase.READ, error);
            }
        });
    }

    private void fail(TransportFailure.Reason reason, TransportFailure.Phase phase, Throwable cause) {
        if (result.complete(new ExchangeResult.Failed(new TransportFailure(reason, phase, cause))) && channel != null) {
            channel.close();
        }
    }
}
