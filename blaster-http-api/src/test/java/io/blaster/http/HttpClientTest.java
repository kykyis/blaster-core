package io.blaster.http;

import java.net.URI;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.Failure;
import io.blaster.api.UserContext;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HttpClientTest {
    @Test
    void preparesAnActionWithoutExchangingAndPreservesTheTransportFailure() throws Exception {
        var attempts = new AtomicInteger();
        var failure = new TransportFailure(TransportFailure.Reason.CONNECT_FAILED, TransportFailure.Phase.CONNECT, null);
        var client = new HttpClient((request, context) -> {
            attempts.incrementAndGet();
            return new ExchangeHandle(CompletableFuture.completedFuture(new ExchangeResult.Failed(failure)), () -> {});
        });
        var action = client.get(URI.create("http://localhost")).send().asText();

        assertEquals(0, attempts.get());
        var outcome = action.evaluate(new UserContext(UUID.randomUUID(), "http", 1));
        assertEquals(1, attempts.get());
        assertEquals("CONNECT_FAILED", outcome.failure().reason());
        assertEquals(Failure.Phase.CONNECT, outcome.failure().phase());
        assertSame(failure, outcome.failure().detail(TransportFailure.class));
    }
}
