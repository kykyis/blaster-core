package io.blaster.http.netty.internal.client;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.AttemptCounter;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PoolShutdownTest {
    @Test
    void closingSettlesAnActiveReadAndAQueuedExchangeWithoutWritingAgain() throws Exception {
        var settings = new NettyHttpSettings(Duration.ofSeconds(1), Duration.ofSeconds(5), 1, 1);
        var attempts = new AttemptCounter();
        var context = new ExchangeContext(Optional.empty(), System::nanoTime, attempts);
        try (var transport = new TransportClient(settings); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var request = HttpRequestSpec.get(Loopback.uri(server, "/")).build();
            var active = transport.exchange(request, context);
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                assertEquals("GET / HTTP/1.1", Loopback.request(socket).getFirst());
                var queued = transport.exchange(request, context);
                transport.nextLoop().submit(() -> {
                }).get(5, TimeUnit.SECONDS);
                assertFalse(queued.result().toCompletableFuture().isDone());

                transport.close();

                assertClosed(active.result().toCompletableFuture().get(5, TimeUnit.SECONDS),
                        TransportFailure.Phase.READ);
                assertClosed(queued.result().toCompletableFuture().get(5, TimeUnit.SECONDS),
                        TransportFailure.Phase.ACQUIRE);
                assertClosed(transport.exchange(request, context).result().toCompletableFuture().join(),
                        TransportFailure.Phase.ACQUIRE);
                assertEquals(1, attempts.count());
                assertEquals(-1, socket.getInputStream().read());
            }
        }
    }

    private static void assertClosed(ExchangeResult result, TransportFailure.Phase phase) {
        var failure = assertInstanceOf(ExchangeResult.Failed.class, result).failure();
        assertEquals(TransportFailure.Reason.TRANSPORT_CLOSED, failure.reason());
        assertEquals(phase, failure.phase());
    }
}
