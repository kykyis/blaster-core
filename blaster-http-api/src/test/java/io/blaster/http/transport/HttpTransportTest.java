package io.blaster.http.transport;

import java.net.URI;
import java.net.http.HttpHeaders;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.response.RawResponse;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HttpTransportTest {
    @Test
    void distinguishesAttemptCancellationAndCompletion() {
        var request = HttpRequestSpec.get(URI.create("http://localhost")).build();
        var context = ExchangeContext.unbounded();
        var calls = new AtomicInteger();
        var cancellations = new AtomicInteger();
        var raw = RawResponse.copyOf(200, HttpHeaders.of(Map.of(), (name, value) -> true), ByteBuffer.allocate(0));
        var result = new CompletableFuture<ExchangeResult>();
        HttpTransport transport = (spec, exchange) -> {
            assertSame(request, spec);
            assertSame(context, exchange);
            calls.incrementAndGet();
            return new ExchangeHandle(result, cancellations::incrementAndGet);
        };

        var first = transport.exchange(request, context);
        assertFalse(first.result().toCompletableFuture().isDone());

        first.cancel();
        assertFalse(first.result().toCompletableFuture().isDone());

        result.complete(new ExchangeResult.Success(raw));
        assertSame(raw, ((ExchangeResult.Success) first.result().toCompletableFuture().join()).response());

        assertEquals(1, calls.get());
        assertEquals(1, cancellations.get());
    }

    @Test
    void exposesCompletedTransportFailures() {
        var request = HttpRequestSpec.get(URI.create("http://localhost")).build();
        var context = ExchangeContext.unbounded();
        var failure = new TransportFailure(TransportFailure.Reason.CONNECT_FAILED, TransportFailure.Phase.CONNECT,
                null);
        HttpTransport failed = (spec, exchange) -> new ExchangeHandle(
                CompletableFuture.completedFuture(new ExchangeResult.Failed(failure)), () -> {
                });
        assertEquals(new ExchangeResult.Failed(failure),
                failed.exchange(request, context).result().toCompletableFuture().join());
    }
}
