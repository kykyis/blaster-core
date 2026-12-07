package io.blaster.http.netty.internal.transport;

import java.net.URI;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.internal.connection.NioResources;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OriginBudgetTest {
    @Test
    void rejectsNewOriginsBeforeDnsWhileKeepingExistingOriginUsable() throws Exception {
        var settings = new NettyHttpSettings(Duration.ofSeconds(1), Duration.ofSeconds(5),
                4, 64, null, Duration.ofSeconds(3), 1024, 1);
        var lookups = new AtomicInteger();
        try (var client = new TransportClient(new NioResources(1), (loop, origin) -> {
            lookups.incrementAndGet();
            return loop.newFailedFuture(new java.net.UnknownHostException(origin.host()));
        }, null, settings)) {
            var first = HttpRequestSpec.get(URI.create("http://first.test")).build();
            var equivalent = HttpRequestSpec.get(URI.create("http://FIRST.test:80/other")).build();
            var other = HttpRequestSpec.get(URI.create("http://other.test")).build();
            assertEquals(TransportFailure.Reason.DNS_FAILED, failure(client, first).reason());
            var rejected = failure(client, other);
            assertEquals(TransportFailure.Reason.ORIGIN_LIMIT_REACHED, rejected.reason());
            assertEquals(TransportFailure.Phase.ACQUIRE, rejected.phase());
            assertEquals(TransportFailure.Reason.DNS_FAILED, failure(client, equivalent).reason());
            assertEquals(2, lookups.get());
        }
    }

    private static TransportFailure failure(TransportClient client, HttpRequestSpec request) throws Exception {
        var context = ExchangeContext.unbounded();
        var result = client.exchange(request, context).result().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(0, context.attempts().count());
        return assertInstanceOf(ExchangeResult.Failed.class, result).failure();
    }
}
