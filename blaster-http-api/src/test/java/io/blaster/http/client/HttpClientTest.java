package io.blaster.http.client;

import java.net.URI;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.context.UserContext;
import io.blaster.api.failure.Failure;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HttpClientTest {
    @Test
    void preparesAnActionWithoutExchangingAndPreservesTheTransportFailure() throws Exception {
        var attempts = new AtomicInteger();
        var failure = new TransportFailure(TransportFailure.Reason.CONNECT_FAILED, TransportFailure.Phase.CONNECT,
                null);
        var client = new HttpClient((request, context) -> {
            attempts.incrementAndGet();
            return new ExchangeHandle(CompletableFuture.completedFuture(new ExchangeResult.Failed(failure)), () -> {
            });
        });
        var action = client.get(URI.create("http://localhost")).send().asText();

        assertEquals(0, attempts.get());
        var outcome = action.evaluate(new UserContext(UUID.randomUUID(), "http", 1));
        assertEquals(1, attempts.get());
        assertEquals("CONNECT_FAILED", outcome.failure().reason());
        assertEquals(Failure.Phase.CONNECT, outcome.failure().phase());
        assertSame(failure, outcome.failure().detail(TransportFailure.class));
    }

    @Test
    void mapsEveryTransportPhaseAndRetainsTheTypedDiagnostic() throws Exception {
        var phases = Map.of(
                TransportFailure.Phase.ACQUIRE, Failure.Phase.ACQUIRE,
                TransportFailure.Phase.DNS, Failure.Phase.DNS,
                TransportFailure.Phase.CONNECT, Failure.Phase.CONNECT,
                TransportFailure.Phase.TLS, Failure.Phase.TLS,
                TransportFailure.Phase.WRITE, Failure.Phase.WRITE,
                TransportFailure.Phase.READ, Failure.Phase.READ);
        assertEquals(Set.of(TransportFailure.Phase.values()), phases.keySet());
        var user = new UserContext(UUID.randomUUID(), "http", 1);

        for (var entry : phases.entrySet()) {
            var cause = new IllegalStateException("Example transport failure");
            var failure = new TransportFailure(TransportFailure.Reason.TIMEOUT, entry.getKey(), cause);
            var client = new HttpClient((request, context) -> new ExchangeHandle(
                    CompletableFuture.completedFuture(new ExchangeResult.Failed(failure)), () -> {
                    }));
            var outcome = client.get("http://localhost").send().asText().evaluate(user);
            assertEquals(entry.getValue(), outcome.failure().phase());
            assertEquals("TIMEOUT", outcome.failure().reason());
            assertSame(cause, outcome.failure().cause());
            assertSame(failure, outcome.failure().detail(TransportFailure.class));
        }
    }
}
