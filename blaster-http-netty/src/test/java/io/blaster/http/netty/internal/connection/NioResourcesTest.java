package io.blaster.http.netty.internal.connection;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.concurrent.TimeUnit;

import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.socket.nio.NioSocketChannel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NioResourcesTest {
    @Test
    void opensAJavaNioChannelAndTerminatesTheGroup() throws Exception {
        var resources = new NioResources(1);
        try (resources; var server = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
            var connect = resources.connect(resources.next(), new InetSocketAddress(server.getInetAddress(),
                    server.getLocalPort()), new ChannelInboundHandlerAdapter());
            assertTrue(connect.await(5, TimeUnit.SECONDS));
            assertTrue(connect.isSuccess(), () -> String.valueOf(connect.cause()));
            assertInstanceOf(NioSocketChannel.class, connect.channel());
            connect.channel().close().sync();
        }
        assertTrue(resources.terminated());
    }

    @Test
    void closesFailedConnectionAndTerminatesTheGroup() throws Exception {
        var resources = new NioResources(1);
        InetSocketAddress address;
        try (var server = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
            address = (InetSocketAddress) server.getLocalSocketAddress();
        }
        try (resources) {
            var connect = resources.connect(resources.next(), address, new ChannelInboundHandlerAdapter());
            assertTrue(connect.await(5, TimeUnit.SECONDS));
            assertFalse(connect.isSuccess());
            assertTrue(connect.channel().closeFuture().await(5, TimeUnit.SECONDS));
        }
        assertTrue(resources.terminated());
    }
}
