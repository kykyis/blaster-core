package io.blaster.http.netty.internal.client;

import java.time.Duration;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.internal.connection.NioResources;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClosePublicationTest {
    @Test
    void waitsForPublicationButAllowsASubscriberToJoinTheSameClose() throws Exception {
        var publications = new LinkedBlockingQueue<Runnable>();
        var resource = new NioResources(1);
        try (var transport = new TransportClient(resource, null, null, new NettyHttpSettings(), publications::add);
                var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var active = transport.exchange(HttpRequestSpec.get(Loopback.uri(server, "/")).build(),
                    ExchangeContext.unbounded());
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                Loopback.request(socket);
                var subscribed = active.result().thenRun(transport::close).toCompletableFuture();
                var outcome = new AtomicReference<ExchangeResult>();
                var error = new AtomicReference<Throwable>();
                var closer = Thread.startVirtualThread(() -> {
                    try {
                        transport.close();
                        outcome.set(active.result().toCompletableFuture().getNow(null));
                    } catch (Throwable failure) {
                        error.set(failure);
                    }
                });
                var publish = publications.poll(5, TimeUnit.SECONDS);
                assertNotNull(publish);
                Thread publisher;
                try {
                    assertEquals(-1, socket.getInputStream().read());
                    assertFalse(closer.join(Duration.ofMillis(100)));
                    assertFalse(active.result().toCompletableFuture().isDone());
                } finally {
                    publisher = Thread.startVirtualThread(publish);
                }
                assertTrue(closer.join(Duration.ofSeconds(5)));
                assertTrue(publisher.join(Duration.ofSeconds(5)));
                assertNull(error.get());
                assertEquals(TransportFailure.Reason.TRANSPORT_CLOSED,
                        assertInstanceOf(ExchangeResult.Failed.class, outcome.get()).failure().reason());
                subscribed.get(5, TimeUnit.SECONDS);
            }
        }
    }
}
