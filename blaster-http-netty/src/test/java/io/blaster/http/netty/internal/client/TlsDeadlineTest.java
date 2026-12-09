package io.blaster.http.netty.internal.client;

import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.NettyHttpTransport;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.AttemptCounter;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TlsDeadlineTest {
    @Test
    void appliesTheTlsSpecificDeadlineAndTheOverallDeadlineBeforeAnyHttpWrite() throws Exception {
        verifyTimeout(Duration.ofSeconds(4), Duration.ofMillis(250), TransportFailure.Reason.TLS_HANDSHAKE_TIMEOUT);
        verifyTimeout(Duration.ofMillis(750), Duration.ofSeconds(3), TransportFailure.Reason.TIMEOUT);
    }

    private static void verifyTimeout(Duration overall, Duration tls, TransportFailure.Reason reason) throws Exception {
        var settings = new NettyHttpSettings(Duration.ofSeconds(1), overall, 4, 64, null, tls);
        var attempts = new AttemptCounter();
        try (var transport = new NettyHttpTransport(settings); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var plain = Loopback.uri(server, "/");
            var request = HttpRequestSpec.get(URI.create("https://" + plain.getRawAuthority() + "/")).build();
            var exchange = transport.exchange(request,
                    new ExchangeContext(Optional.empty(), System::nanoTime, attempts));
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                assertEquals(22, socket.getInputStream().read(), "TLS handshake record");
                var failure = assertInstanceOf(ExchangeResult.Failed.class,
                        exchange.result().toCompletableFuture().get(5, TimeUnit.SECONDS)).failure();
                assertEquals(reason, failure.reason());
                assertEquals(TransportFailure.Phase.TLS, failure.phase());
                assertEquals(0, attempts.count());
                assertTrue(socket.getInputStream().readAllBytes().length > 0);
            }
        }
    }
}
