package io.blaster.example.http;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.core.run.Runner;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.http.client.HttpClient;
import io.blaster.http.client.HttpClientSettings;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.NettyHttpTransport;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.spi.ClientHandle;
import io.blaster.spi.ProtocolProvider;
import io.blaster.spi.ProviderCatalog;
import io.blaster.spi.TransportScope;

import org.junit.jupiter.api.Test;

import static io.blaster.example.http.OrderServer.Mode.TIMEOUT_RECOVERY;
import static org.junit.jupiter.api.Assertions.*;

class ControlledOrderTimeoutTest {
    @Test
    void advancesTheExchangeDeadlineAfterTheServerReceivesCreate() throws Exception {
        var clock = new AtomicLong();
        var provider = new ControlledProvider(clock);
        var bootstrap = new Bootstrap(new Runner(), ProviderCatalog.of(provider));
        var requestTimeout = Duration.ofSeconds(30);
        try (var server = new OrderServer(TIMEOUT_RECOVERY)) {
            var confirmations = new ArrayList<String>();
            var handle = OrderScenario.start(bootstrap, server.baseUrl(), requestTimeout, Duration.ofSeconds(5),
                    confirmations::add);
            assertTrue(server.awaitCreate(Duration.ofSeconds(5)));
            assertEquals(List.of(new OrderServer.Request("POST", "/orders")), server.requests());
            clock.set(requestTimeout.toNanos());
            server.releaseCreate();

            var outcome = handle.outcome().toCompletableFuture().get(8, TimeUnit.SECONDS);
            handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(provider.clientClosed.get());
            assertTrue(provider.transportClosed.get());
            assertEquals(List.of("fallback-order"), confirmations);
            assertEquals(List.of(new OrderServer.Request("POST", "/orders"),
                    new OrderServer.Request("POST", "/orders/fallback-order/confirm")), server.requests());
            assertRecoveryMetrics(outcome);
            assertSame(outcome, handle.outcome().toCompletableFuture().get());
        }
    }

    private static void assertRecoveryMetrics(RunOutcome outcome) {
        var metrics = outcome.httpMetrics();

        assertEquals(2, metrics.total().attempts());
        assertEquals(2, metrics.total().completed());
        assertEquals(2, metrics.total().successes());
        assertEquals(1, metrics.actions().get("createOrder").completed());
        assertEquals(1, metrics.actions().get("createOrder").attempts());
    }

    private record ControlledProvider(AtomicLong clock, AtomicBoolean clientClosed, AtomicBoolean transportClosed)
            implements
                ProtocolProvider<HttpClient, HttpClientSettings> {
        ControlledProvider(AtomicLong clock) {
            this(clock, new AtomicBoolean(), new AtomicBoolean());
        }

        public String id() {
            return "http";
        }
        public Class<HttpClient> clientType() {
            return HttpClient.class;
        }
        public Class<HttpClientSettings> settingsType() {
            return HttpClientSettings.class;
        }

        public TransportScope<HttpClient, HttpClientSettings> openTransport() {
            return new TransportScope<>() {
                private NettyHttpTransport transport;

                @Override
                public ClientHandle<HttpClient> openClient(String name, HttpClientSettings settings) {
                    var configuration = new NettyHttpSettings(settings.connectTimeout(), settings.requestTimeout(),
                            settings.maxConnectionsPerOrigin(), settings.maxPendingAcquiresPerOrigin());
                    transport = new NettyHttpTransport(configuration);
                    var client = new HttpClient((request, context) -> transport.exchange(request,
                            new ExchangeContext(context.remainingBudget(), clock::get, context.attempts())));
                    return new ClientHandle<>(client.withBaseUrl(settings.baseUrl()), () -> clientClosed.set(true));
                }

                @Override
                public void close() {
                    if (transport != null) {
                        transport.close();
                    }
                    transportClosed.set(true);
                }
            };
        }
    }
}
