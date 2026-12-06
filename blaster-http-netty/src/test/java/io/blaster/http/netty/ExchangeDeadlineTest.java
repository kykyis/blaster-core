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

import static org.junit.jupiter.api.Assertions.*;

class ExchangeDeadlineTest {
    @Test
    void rejectsACompleteResponseAtTheAbsoluteDeadlineEvenBeforeTheTimerRuns() throws Exception {
        var time = new AtomicLong();
        var attempts = new AtomicInteger();
        try (var client = new NettyHttpTransport(); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var context = new ExchangeContext(Optional.of(Duration.ofSeconds(4)), time::get, attempts::incrementAndGet);
            var request = HttpRequestSpec.get(Loopback.uri(server, "/")).build();
            var exchange = client.exchange(request, context);
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                Loopback.request(socket);
                Loopback.send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\na");
                time.set(Duration.ofSeconds(4).toNanos());
                Loopback.send(socket, "b");
                var failed = assertInstanceOf(ExchangeResult.Failed.class, exchange.result().get(5, TimeUnit.SECONDS));
                assertEquals(TransportFailure.Reason.TIMEOUT, failed.failure().reason());
                assertEquals(TransportFailure.Phase.READ, failed.failure().phase());
                assertEquals(1, attempts.get());
                assertEquals(-1, socket.getInputStream().read());
            }
        }
    }

    @Test
    void performsNoConnectionOrWriteWhenTheVuBudgetHasExpired() throws Exception {
        try (var client = new NettyHttpTransport(new NioResources(1), (loop, origin) -> fail("DNS must not start"))) {
            var attempts = new AtomicInteger();
            var context = new ExchangeContext(Optional.of(Duration.ZERO), System::nanoTime, attempts::incrementAndGet);
            var exchange = client.exchange(HttpRequestSpec.get(java.net.URI.create("http://unused.test")).build(), context);
            var failed = assertInstanceOf(ExchangeResult.Failed.class, exchange.result().get(5, TimeUnit.SECONDS));
            assertEquals(TransportFailure.Reason.TIMEOUT, failed.failure().reason());
            assertEquals(TransportFailure.Phase.ACQUIRE, failed.failure().phase());
            assertEquals(0, attempts.get());
        }
    }
}
