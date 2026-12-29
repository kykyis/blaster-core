package io.blaster.http.netty.internal.client;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.internal.connection.NioResources;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RejectedPublicationTest {
    @Test
    void publishesOffTheEventLoopWhenCancellationRacesWithCloseAndPublisherRejects() throws Exception {
        var submissions = new AtomicInteger();
        var resources = new NioResources(1);
        var loop = resources.next();
        try (var transport = new TransportClient(resources, null, null, new NettyHttpSettings(), task -> {
            submissions.incrementAndGet();
            throw new RejectedExecutionException("Publisher unavailable");
        }); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var active = transport.exchange(HttpRequestSpec.get(Loopback.uri(server, "/")).build(),
                    ExchangeContext.unbounded());
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                Loopback.request(socket);

                var subscriber = active.result().thenApply(outcome -> Thread.currentThread())
                        .toCompletableFuture();
                var waitingUser = Thread.startVirtualThread(() -> active.result().toCompletableFuture().join());

                var start = new CountDownLatch(1);
                var cancel = CompletableFuture.runAsync(() -> {
                    await(start);
                    active.cancel();
                }, Thread::startVirtualThread);
                var close = CompletableFuture.runAsync(() -> {
                    await(start);
                    transport.close();
                }, Thread::startVirtualThread);
                start.countDown();

                cancel.get(5, TimeUnit.SECONDS);
                close.get(5, TimeUnit.SECONDS);
                assertTrue(waitingUser.join(Duration.ofSeconds(5)));
                assertInstanceOf(ExchangeResult.Failed.class, active.result().toCompletableFuture().get(5,
                        TimeUnit.SECONDS));

                var publisher = subscriber.get(5, TimeUnit.SECONDS);
                assertFalse(loop.inEventLoop(publisher));
                assertTrue(publisher.join(Duration.ofSeconds(5)));
                assertEquals(0, transport.activeExchanges());
                assertEquals(1, submissions.get());
            }
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }
}
