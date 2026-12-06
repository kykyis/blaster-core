package io.blaster.http.netty;

import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;

import io.blaster.http.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.HttpTransport;
import io.blaster.http.transport.TransportFailure;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoop;
import io.netty.channel.socket.SocketChannel;

import static io.blaster.http.transport.TransportFailure.Reason.*;

public final class NettyHttpTransport implements HttpTransport, AutoCloseable {
    private final NioResources resources = new NioResources(1);

    EventLoop nextLoop() {
        return resources.next();
    }

    @Override
    public ExchangeHandle exchange(HttpRequestSpec request, ExchangeContext context) {
        var reader = new ResponseReader();
        var uri = request.uri();
        var address = new InetSocketAddress(uri.getHost(), uri.getPort() < 0 ? 80 : uri.getPort());
        var connect = resources.connect(nextLoop(), address, new ChannelInitializer<SocketChannel>() {
            @Override
            protected void initChannel(SocketChannel channel) {
                channel.pipeline().addLast(ResponseReader.codec(), reader);
            }
        });
        var result = new CompletableFuture<ExchangeResult>();
        connect.addListener(connected -> {
            if (!connected.isSuccess()) {
                fail(result, CONNECT_FAILED, TransportFailure.Phase.CONNECT, connected.cause());
                return;
            }
            var channel = connect.channel();
            var write = channel.writeAndFlush(RequestWriter.encode(request));
            write.addListener(written -> {
                if (!written.isSuccess()) {
                    fail(result, WRITE_FAILED, TransportFailure.Phase.WRITE, written.cause());
                    channel.close();
                }
            });
            reader.result.whenComplete((response, error) -> {
                if (error == null) {
                    result.complete(new ExchangeResult.Success(response));
                } else if (error instanceof ReadFailure failure) {
                    fail(result, failure.reason(), TransportFailure.Phase.READ, failure.getCause());
                } else {
                    fail(result, RESPONSE_INCOMPLETE, TransportFailure.Phase.READ, error);
                }
                channel.close();
            });
        });
        return new ExchangeHandle(result, () -> connect.channel().close());
    }

    private static void fail(CompletableFuture<ExchangeResult> result, TransportFailure.Reason reason,
                             TransportFailure.Phase phase, Throwable cause) {
        result.complete(new ExchangeResult.Failed(new TransportFailure(reason, phase, cause)));
    }

    @Override
    public void close() {
        resources.close();
    }
}
