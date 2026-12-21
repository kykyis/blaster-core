package io.blaster.http.netty.internal.client;

import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.AttemptCounter;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import org.junit.jupiter.api.Test;

import static io.blaster.http.netty.internal.client.OriginPoolLimitTest.exchange;
import static io.blaster.http.netty.internal.client.OriginPoolLimitTest.respond;
import static org.junit.jupiter.api.Assertions.*;

class PoolCancellationTest {
    @Test
    void removesCancelledWaitersWithoutSending() throws Exception {
        var settings = new NettyHttpSettings(Duration.ofSeconds(1), Duration.ofSeconds(5), 1, 1);
        try (var transport = new TransportClient(settings); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var active = exchange(transport, server, "/active");
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                Loopback.request(socket);

                var cancelled = exchange(transport, server, "/cancelled");
                cancelled.cancel();
                var failure = assertInstanceOf(ExchangeResult.Failed.class,
                        cancelled.result().toCompletableFuture().get(5, TimeUnit.SECONDS)).failure();
                assertEquals(TransportFailure.Reason.CANCELLED, failure.reason());
                assertEquals(TransportFailure.Phase.ACQUIRE, failure.phase());

                respond(socket);
                assertInstanceOf(ExchangeResult.Success.class,
                        active.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertNextRequestIsSent(transport, server, socket);
            }
        }
    }

    @Test
    void skipsExpiredWaitersWithoutSending() throws Exception {
        var settings = new NettyHttpSettings(Duration.ofSeconds(1), Duration.ofSeconds(5), 1, 1);
        var notifications = new AtomicInteger();
        var attempts = new AttemptCounter(notifications::incrementAndGet);
        var clock = new AtomicLong();

        try (var transport = new TransportClient(settings); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var active = exchange(transport, server, "/active");
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                Loopback.request(socket);

                var expired = transport.exchange(HttpRequestSpec.get(Loopback.uri(server, "/expired")).build(),
                        new ExchangeContext(Optional.of(Duration.ofSeconds(3)), clock::get, attempts));
                transport.nextLoop().submit(() -> {
                }).get(5, TimeUnit.SECONDS);
                assertFalse(expired.result().toCompletableFuture().isDone());

                clock.set(Duration.ofSeconds(3).toNanos());
                respond(socket);
                assertInstanceOf(ExchangeResult.Success.class,
                        active.result().toCompletableFuture().get(5, TimeUnit.SECONDS));

                var failure = assertInstanceOf(ExchangeResult.Failed.class,
                        expired.result().toCompletableFuture().get(5, TimeUnit.SECONDS)).failure();
                assertEquals(TransportFailure.Reason.TIMEOUT, failure.reason());
                assertEquals(TransportFailure.Phase.ACQUIRE, failure.phase());
                assertEquals(0, attempts.count());
                assertEquals(0, notifications.get());

                assertNextRequestIsSent(transport, server, socket);
            }
        }
    }

    private static void assertNextRequestIsSent(TransportClient transport, ServerSocket server, Socket socket)
            throws Exception {
        var next = exchange(transport, server, "/next");

        assertEquals("GET /next HTTP/1.1", Loopback.request(socket).getFirst());
        respond(socket);
        assertInstanceOf(ExchangeResult.Success.class, next.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
    }
}
