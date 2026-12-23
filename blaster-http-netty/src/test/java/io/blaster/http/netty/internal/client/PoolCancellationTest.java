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
import io.blaster.http.transport.ExchangeHandle;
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
                cancelAndAssert(cancelled);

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
                awaitQueued(transport, expired);

                clock.set(Duration.ofSeconds(3).toNanos());
                respond(socket);
                assertInstanceOf(ExchangeResult.Success.class,
                        active.result().toCompletableFuture().get(5, TimeUnit.SECONDS));

                assertAcquireFailure(expired, TransportFailure.Reason.TIMEOUT);
                assertEquals(0, attempts.count());
                assertEquals(0, notifications.get());

                assertNextRequestIsSent(transport, server, socket);
            }
        }
    }

    @Test
    void removesCancelledAndExpiredWaitersFromTheSamePool() throws Exception {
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

                var context = new ExchangeContext(Optional.of(Duration.ofSeconds(3)), clock::get, attempts);
                var cancelled = transport.exchange(HttpRequestSpec.get(Loopback.uri(server, "/cancelled")).build(),
                        context);
                awaitQueued(transport, cancelled);
                cancelAndAssert(cancelled);

                var expired = transport.exchange(HttpRequestSpec.get(Loopback.uri(server, "/expired")).build(),
                        context);
                awaitQueued(transport, expired);

                clock.set(Duration.ofSeconds(3).toNanos());
                respond(socket);
                assertInstanceOf(ExchangeResult.Success.class,
                        active.result().toCompletableFuture().get(5, TimeUnit.SECONDS));

                assertAcquireFailure(expired, TransportFailure.Reason.TIMEOUT);
                assertEquals(0, attempts.count());
                assertEquals(0, notifications.get());

                assertNextRequestIsSent(transport, server, socket);
            }
        }
    }

    private static void awaitQueued(TransportClient transport, ExchangeHandle waiter) throws Exception {
        transport.nextLoop().submit(() -> {
        }).get(5, TimeUnit.SECONDS);
        assertFalse(waiter.result().toCompletableFuture().isDone());
    }

    private static void cancelAndAssert(ExchangeHandle waiter) throws Exception {
        waiter.cancel();
        assertAcquireFailure(waiter, TransportFailure.Reason.CANCELLED);
    }

    private static void assertAcquireFailure(ExchangeHandle waiter, TransportFailure.Reason reason) throws Exception {
        var failure = assertInstanceOf(ExchangeResult.Failed.class,
                waiter.result().toCompletableFuture().get(5, TimeUnit.SECONDS)).failure();
        assertEquals(reason, failure.reason());
        assertEquals(TransportFailure.Phase.ACQUIRE, failure.phase());
    }

    private static void assertNextRequestIsSent(TransportClient transport, ServerSocket server, Socket socket)
            throws Exception {
        var next = exchange(transport, server, "/next");

        assertEquals("GET /next HTTP/1.1", Loopback.request(socket).getFirst());
        respond(socket);
        assertInstanceOf(ExchangeResult.Success.class, next.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
    }
}
