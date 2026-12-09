package io.blaster.http.netty.internal.client;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.NettyHttpTransport;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.HttpTransport;
import io.blaster.http.transport.TransportFailure;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OriginPoolLimitTest {
    @Test
    void queuesInFifoOrderAndRejectsWhenTheQueueIsFull() throws Exception {
        var settings = new NettyHttpSettings(Duration.ofSeconds(1), Duration.ofSeconds(5), 1, 2);
        try (var transport = new NettyHttpTransport(settings); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var active = exchange(transport, server, "/active");
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                assertEquals("GET /active HTTP/1.1", Loopback.request(socket).getFirst());
                var first = exchange(transport, server, "/first");
                var second = exchange(transport, server, "/second");
                var rejected = exchange(transport, server, "/rejected");
                var failure = assertInstanceOf(ExchangeResult.Failed.class,
                        rejected.result().toCompletableFuture().get(5, TimeUnit.SECONDS)).failure();
                assertEquals(TransportFailure.Reason.POOL_QUEUE_FULL, failure.reason());
                assertEquals(TransportFailure.Phase.ACQUIRE, failure.phase());
                assertFalse(first.result().toCompletableFuture().isDone());
                assertFalse(second.result().toCompletableFuture().isDone());

                respond(socket);
                assertInstanceOf(ExchangeResult.Success.class,
                        active.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertEquals("GET /first HTTP/1.1", Loopback.request(socket).getFirst());
                respond(socket);
                assertInstanceOf(ExchangeResult.Success.class,
                        first.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertEquals("GET /second HTTP/1.1", Loopback.request(socket).getFirst());
                respond(socket);
                assertInstanceOf(ExchangeResult.Success.class,
                        second.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void isolatesCapacityAcrossClientsAndOrigins() throws Exception {
        var settings = new NettyHttpSettings(Duration.ofSeconds(1), Duration.ofSeconds(5), 1, 0);
        try (var first = new NettyHttpTransport(settings);
                var second = new NettyHttpTransport(settings);
                var a = Loopback.listen();
                var b = Loopback.listen()) {
            a.setSoTimeout(5000);
            b.setSoTimeout(5000);
            var blocking = exchange(first, a, "/active");
            try (var blocked = a.accept()) {
                blocked.setSoTimeout(5000);
                Loopback.request(blocked);
                var otherOrigin = exchange(first, b, "/other-origin");
                var otherClient = exchange(second, a, "/other-client");
                try (var originSocket = b.accept(); var clientSocket = a.accept()) {
                    originSocket.setSoTimeout(5000);
                    clientSocket.setSoTimeout(5000);
                    assertEquals("GET /other-origin HTTP/1.1", Loopback.request(originSocket).getFirst());
                    assertEquals("GET /other-client HTTP/1.1", Loopback.request(clientSocket).getFirst());
                    respond(originSocket);
                    respond(clientSocket);
                    assertInstanceOf(ExchangeResult.Success.class,
                            otherOrigin.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
                    assertInstanceOf(ExchangeResult.Success.class,
                            otherClient.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
                    assertFalse(blocking.result().toCompletableFuture().isDone());
                    respond(blocked);
                }
            }
        }
    }

    static ExchangeHandle exchange(HttpTransport transport, java.net.ServerSocket server,
            String path) {
        return transport.exchange(HttpRequestSpec.get(Loopback.uri(server, path)).build(), ExchangeContext.unbounded());
    }

    static void respond(java.net.Socket socket) throws java.io.IOException {
        Loopback.send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
    }
}
