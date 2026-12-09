package io.blaster.http.netty.internal.client;

import java.util.concurrent.TimeUnit;

import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NettyGetTest {
    @Test
    void sendsOneGetAndLeavesTheEventLoopFreeWhileWaitingForTheBody() throws Exception {
        try (var transport = new TransportClient(new NettyHttpSettings()); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var result = transport.exchange(
                    HttpRequestSpec.get(Loopback.uri(server, "/path?q=1")).header("Connection", "close").build(),
                    ExchangeContext.unbounded()).result().toCompletableFuture();
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                assertEquals("GET /path?q=1 HTTP/1.1", Loopback.request(socket).getFirst());
                Loopback.send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nab");
                assertTrue(transport.nextLoop().submit(() -> true).get(5, TimeUnit.SECONDS));
                assertFalse(result.isDone());
                Loopback.send(socket, "cd");
                assertEquals(200, assertInstanceOf(ExchangeResult.Success.class, result.get(5, TimeUnit.SECONDS))
                        .response().status());
                assertEquals(-1, socket.getInputStream().read());
            }
        }
    }
}
