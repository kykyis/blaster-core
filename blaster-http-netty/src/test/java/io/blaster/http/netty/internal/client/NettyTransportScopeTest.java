package io.blaster.http.netty.internal.client;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import io.blaster.api.context.UserContext;
import io.blaster.http.client.HttpClientSettings;
import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.internal.connection.NioResources;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import io.netty.channel.DefaultChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NettyTransportScopeTest {
    @Test
    void closingOneClientLeavesItsSiblingAndSharedLoopsUsable() throws Exception {
        var resources = new NioResources(1);
        try (var scope = new NettyTransportScope(resources); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var settings = new HttpClientSettings(Loopback.uri(server, "/"));
            var first = scope.openClient("first", settings);
            var second = scope.openClient("second", settings);
            var user = new UserContext(UUID.randomUUID(), "test", 1);

            first.close();
            assertFalse(resources.terminated());
            var failed = first.client().get("closed").send().asText().evaluate(user);
            assertEquals("TRANSPORT_CLOSED", failed.failure().reason());

            var exchange = CompletableFuture.supplyAsync(() -> {
                try {
                    return second.client().get("working").send().asText().evaluate(user);
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            });
            try (var connection = server.accept()) {
                connection.setSoTimeout(5000);
                assertEquals("GET /working HTTP/1.1", Loopback.request(connection).getFirst());
                Loopback.send(connection, "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok");
                assertEquals("ok", exchange.get(5, TimeUnit.SECONDS).value().body());
                scope.close();
                assertEquals(-1, connection.getInputStream().read());
            }
            assertTrue(resources.terminated());
            assertThrows(IllegalStateException.class, () -> scope.openClient("late", settings));
        }
    }

    @Test
    void closeSettlesPendingTcpOpenAndQueuedAcquireBeforeReturning() throws Exception {
        var pendingConnect = new CompletableFuture<DefaultChannelPromise>();
        var resource = new NioResources(1);
        var settings = new NettyHttpSettings(Duration.ofSeconds(20), Duration.ofSeconds(30), 1, 1);
        try (var transport = new TransportClient(resource, null, (loop, address, handler, timeout) -> {
            var promise = new DefaultChannelPromise(new EmbeddedChannel(), loop);
            pendingConnect.complete(promise);
            return promise;
        }, settings)) {
            var request = HttpRequestSpec.get(java.net.URI.create("http://127.0.0.1")).build();
            var openingContext = ExchangeContext.unbounded();
            var opening = transport.exchange(request, openingContext);
            var pending = pendingConnect.get(5, TimeUnit.SECONDS);
            var queuedContext = ExchangeContext.unbounded();
            var queued = transport.exchange(request, queuedContext);
            transport.nextLoop().submit(() -> {
            }).get(5, TimeUnit.SECONDS);

            transport.close();

            assertClosed(opening.result().toCompletableFuture().getNow(null), TransportFailure.Phase.CONNECT);
            assertClosed(queued.result().toCompletableFuture().getNow(null), TransportFailure.Phase.ACQUIRE);
            assertTrue(pending.channel().closeFuture().isDone());
            assertEquals(0, openingContext.attempts().count());
            assertEquals(0, queuedContext.attempts().count());
            assertTrue(resource.terminated());
        }
    }

    private static void assertClosed(ExchangeResult result, TransportFailure.Phase phase) {
        var failure = assertInstanceOf(ExchangeResult.Failed.class, result).failure();
        assertEquals(TransportFailure.Reason.TRANSPORT_CLOSED, failure.reason());
        assertEquals(phase, failure.phase());
    }
}
