package io.blaster.http.netty;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import io.blaster.http.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;
import org.junit.jupiter.api.Test;

import static io.blaster.http.netty.OriginPoolLimitTest.exchange;
import static io.blaster.http.netty.OriginPoolLimitTest.respond;
import static org.junit.jupiter.api.Assertions.*;

class PoolCancellationTest {
    @Test
    void removesCancelledWaitersAndSkipsExpiredWaitersWithoutSending() throws Exception {
        var settings = new NettyHttpSettings(Duration.ofSeconds(1), Duration.ofSeconds(5), 1, 1);
        var attempts = new AtomicInteger();
        var clock = new AtomicLong();
        try (var transport = new NettyHttpTransport(settings); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var active = exchange(transport, server, "/active");
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                Loopback.request(socket);
                var cancelled = exchange(transport, server, "/cancelled");
                cancelled.cancel();
                var cancelledResult = assertInstanceOf(ExchangeResult.Failed.class,
                        cancelled.result().get(5, TimeUnit.SECONDS)).failure();
                assertEquals(TransportFailure.Reason.CANCELLED, cancelledResult.reason());
                assertEquals(TransportFailure.Phase.ACQUIRE, cancelledResult.phase());

                var expired = transport.exchange(HttpRequestSpec.get(Loopback.uri(server, "/expired")).build(),
                        new ExchangeContext(Optional.of(Duration.ofSeconds(3)), clock::get, attempts::incrementAndGet));
                transport.nextLoop().submit(() -> {}).get(5, TimeUnit.SECONDS);
                assertFalse(expired.result().isDone());
                clock.set(Duration.ofSeconds(3).toNanos());
                respond(socket);
                assertInstanceOf(ExchangeResult.Success.class, active.result().get(5, TimeUnit.SECONDS));
                var failure = assertInstanceOf(ExchangeResult.Failed.class,
                        expired.result().get(5, TimeUnit.SECONDS)).failure();
                assertEquals(TransportFailure.Reason.TIMEOUT, failure.reason());
                assertEquals(TransportFailure.Phase.ACQUIRE, failure.phase());
                assertEquals(0, attempts.get());

                var next = exchange(transport, server, "/next");
                assertEquals("GET /next HTTP/1.1", Loopback.request(socket).getFirst());
                respond(socket);
                assertInstanceOf(ExchangeResult.Success.class, next.result().get(5, TimeUnit.SECONDS));
            }
        }
    }
}
