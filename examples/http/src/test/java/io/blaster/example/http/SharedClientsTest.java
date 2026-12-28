package io.blaster.example.http;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.api.action.Iteration;
import io.blaster.api.context.UserContext;
import io.blaster.bootstrap.Bootstrap;
import io.blaster.bootstrap.ClientSpec;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.http.client.HttpClient;
import io.blaster.spi.ClientHandle;
import io.blaster.spi.ProtocolProvider;
import io.blaster.spi.ProviderCatalog;
import io.blaster.spi.TransportScope;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SharedClientsTest {
    private final ControlProvider control = new ControlProvider();
    private final AtomicReference<Thread> first = new AtomicReference<>();
    private final AtomicReference<HttpClient> shared = new AtomicReference<>();

    @Test
    void interruptingOneExchangeLeavesBothClientsAvailableToItsPeer() throws Exception {
        var http = ProviderCatalog.discover(getClass().getClassLoader()).require("http");
        assertEquals(io.blaster.spi.ClientAccess.SHARED_CONCURRENT, http.access());
        var bootstrap = new Bootstrap(new Runner(), ProviderCatalog.of(http, control));

        try (var server = new OrderServer(OrderServer.Mode.TIMEOUT_RECOVERY)) {
            var orders = OrderScenario.client(server.baseUrl(), Duration.ofSeconds(30));
            var probe = new ClientSpec<>("probe", "control", AtomicBoolean.class, 1);
            var scenario = new ScenarioPlan("pair", user -> exchange(user, orders.name(), server));

            var plan = new RunPlan(List.of(scenario), new RunSettings("pair", 2));
            var handle = bootstrap.start(plan, List.of(orders, probe));
            var outcome = handle.outcome().toCompletableFuture().get(15, TimeUnit.SECONDS);
            handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);

            assertEquals(1, outcome.actionCounts().cancelled());
            assertEquals(1, outcome.actionCounts().succeeded());
            assertEquals(2, server.requests().size());
            assertTrue(control.closed.get());
        }
    }

    private Iteration exchange(UserContext user, String name, OrderServer server) throws InterruptedException {
        var client = user.client(name, HttpClient.class);
        var closed = user.client("probe", AtomicBoolean.class);
        assertSame(control.closed, closed);

        if (first.compareAndSet(null, Thread.currentThread())) {
            shared.set(client);
            return client.post("/orders").send().asText();
        }

        assertTrue(server.awaitCreate(Duration.ofSeconds(5)));
        first.get().interrupt();
        first.get().join(Duration.ofSeconds(5));

        assertFalse(first.get().isAlive());
        assertSame(shared.get(), client);
        assertFalse(closed.get());
        return client.post(OrderServer.confirmationPath(OrderServer.FALLBACK_ORDER))
                .send().checkStatus("confirmed", 204).asText();
    }

    private static final class ControlProvider implements ProtocolProvider<AtomicBoolean, Integer> {
        private final AtomicBoolean closed = new AtomicBoolean();

        public String id() {
            return "control";
        }

        public Class<AtomicBoolean> clientType() {
            return AtomicBoolean.class;
        }

        public Class<Integer> settingsType() {
            return Integer.class;
        }

        public TransportScope<AtomicBoolean, Integer> openTransport() {
            return new TransportScope<>() {
                public ClientHandle<AtomicBoolean> openClient(String name, Integer settings) {
                    return new ClientHandle<>(closed, () -> assertTrue(closed.compareAndSet(false, true)));
                }

                public void close() {
                    assertTrue(closed.get());
                }
            };
        }
    }
}
