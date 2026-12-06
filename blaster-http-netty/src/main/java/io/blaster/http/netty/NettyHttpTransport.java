package io.blaster.http.netty;

import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;

import io.blaster.http.HttpRequestSpec;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoop;
import io.netty.channel.socket.SocketChannel;

public final class NettyHttpTransport implements AutoCloseable {
    private final NioResources resources = new NioResources(1);

    EventLoop nextLoop() {
        return resources.next();
    }

    CompletableFuture<Integer> getStatus(HttpRequestSpec request) {
        var reader = new ResponseReader();
        var uri = request.uri();
        var address = new InetSocketAddress(uri.getHost(), uri.getPort() < 0 ? 80 : uri.getPort());
        var connect = resources.connect(nextLoop(), address, new ChannelInitializer<SocketChannel>() {
            @Override
            protected void initChannel(SocketChannel channel) {
                channel.pipeline().addLast(ResponseReader.codec(), reader);
            }
        });
        var result = new CompletableFuture<Integer>();
        connect.addListener(connected -> {
            if (!connected.isSuccess()) {
                result.completeExceptionally(connected.cause());
                return;
            }
            var channel = connect.channel();
            reader.result.whenComplete((status, error) -> {
                channel.close();
                if (error == null) {
                    result.complete(status);
                } else {
                    result.completeExceptionally(error);
                }
            });
            channel.writeAndFlush(RequestWriter.encode(request)).addListener(written -> {
                if (!written.isSuccess()) {
                    channel.close();
                    result.completeExceptionally(written.cause());
                }
            });
        });
        return result;
    }

    @Override
    public void close() {
        resources.close();
    }
}
