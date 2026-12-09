package io.blaster.bootstrap;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.blaster.core.run.RunHandle;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.spi.ClientHandle;
import io.blaster.spi.ProtocolProvider;
import io.blaster.spi.ProviderCatalog;
import io.blaster.spi.TransportScope;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class BootstrapTest {
    @Test
    void preflightDoesNotOpenResourcesAndPreparedRunUsesItsSelections() throws Exception {
        var provider = new Fake();
        var original = plan(user -> action("clients", context -> context.client("a", String.class)));
        var specs = List.of(spec("a", 1), spec("b", 2));
        var prepared = bootstrap(provider).preflight(original, specs);
        assertSame(original, prepared.plan());
        assertEquals(specs, prepared.clients());
        assertTrue(provider.events.isEmpty());

        var handle = prepared.start();
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(List.of("open transport", "open a", "open b", "close b", "close a", "close transport"),
                provider.events);
    }

    @Test
    void exposesNamedClientsAndClosesThemAfterTheUser() throws Exception {
        var provider = new Fake();
        var plan = plan(user -> action("clients", context -> {
            assertEquals("a1", context.client("a", String.class));
            assertEquals("b2", context.client("b", String.class));
            assertThrows(IllegalArgumentException.class, () -> context.client("a", Integer.class));
            assertThrows(IllegalArgumentException.class, () -> context.client("missing", String.class));
            return true;
        }));
        var handle = bootstrap(provider).start(plan, List.of(spec("a", 1), spec("b", 2)));
        assertEquals(RunOutcome.Status.COMPLETED,
                handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS).status());
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(List.of("open transport", "open a", "open b", "close b", "close a", "close transport"),
                provider.events);
    }

    @Test
    void validatesTheEntirePlanBeforeOpeningAnyResources() {
        var provider = new Fake();
        var bootstrap = bootstrap(provider);
        var plan = plan(user -> fail());
        assertThrows(IllegalArgumentException.class, () -> bootstrap.start(plan,
                List.of(spec("a", 1), new ClientSpec<>("b", "missing", String.class, 1))));
        assertThrows(IllegalArgumentException.class, () -> bootstrap.start(plan,
                List.of(spec("a", 1), new ClientSpec<>("b", "fake", Integer.class, 1))));
        assertThrows(IllegalArgumentException.class, () -> bootstrap.start(plan,
                List.of(spec("a", 1), new ClientSpec<>("b", "fake", String.class, "wrong"))));
        assertThrows(IllegalArgumentException.class, () -> bootstrap.start(plan, List.of(spec("a", 1), spec("a", 1))));
        assertThrows(IllegalArgumentException.class, () -> bootstrap.start(plan, List.of(spec("a", 1), spec("b", -1))));
        assertTrue(provider.events.isEmpty());
    }

    @Test
    void rollsBackWhenTheSecondClientCannotOpenAndKeepsTheOriginalFailure() {
        var provider = new Fake();
        var problem = assertThrows(IOException.class,
                () -> bootstrap(provider).start(plan(user -> fail()), List.of(spec("a", 1), spec("broken", 2))));
        assertSame(provider.failure, problem);
        assertEquals(List.of("open transport", "open a", "open broken", "close partial broken", "close a",
                "close transport"), provider.events);
    }

    @Test
    void preservesTheOpeningFailureAndInterruptWhenRollbackSucceeds() {
        var provider = new Fake();
        try {
            var problem = assertThrows(IOException.class, () -> bootstrap(provider).start(
                    plan(user -> fail()), List.of(spec("a", 1), spec("interrupted", 2))));
            assertSame(provider.failure, problem);
            assertEquals(List.of("open transport", "open a", "open interrupted", "close a", "close transport"),
                    provider.events);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void exposesTheSameClientDuringRunAndScenarioHooks() throws Exception {
        var provider = new Fake();
        var clients = new java.util.ArrayList<String>();
        var hooks = new io.blaster.core.lifecycle.Lifecycle<io.blaster.core.lifecycle.ScopeContext, io.blaster.core.lifecycle.ScopeResult>(
                context -> clients.add(context.client("orders", String.class)),
                (context, result) -> clients.add(context.client("orders", String.class)));
        var scenario = new ScenarioPlan("demo", user -> action("record", context -> {
            clients.add(context.client("orders", String.class));
            return true;
        }), hooks, io.blaster.core.lifecycle.Lifecycle.none());
        var plan = new RunPlan(List.of(scenario), new RunSettings("demo", 1), hooks);
        var handle = bootstrap(provider).start(plan, List.of(spec("orders", 1)));
        assertEquals(1, handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS).actionCounts().succeeded());
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(5, clients.size());
        for (String client : clients) {
            assertSame(clients.getFirst(), client);
        }
        assertEquals("close transport", provider.events.getLast());
    }

    @Test
    void isolatesTransportOwnershipBetweenOverlappingRuns() throws Exception {
        var provider = new RecordingProvider();
        var bootstrap = new Bootstrap(new Runner(), ProviderCatalog.of(provider));
        var enteredA = new CountDownLatch(1);
        var enteredB = new CountDownLatch(1);
        var releaseA = new CountDownLatch(1);
        var releaseB = new CountDownLatch(1);

        try {
            var runA = startHeldRun(bootstrap, "a", enteredA, releaseA);
            assertTrue(enteredA.await(5, TimeUnit.SECONDS));
            var runB = startHeldRun(bootstrap, "b", enteredB, releaseB);
            assertTrue(enteredB.await(5, TimeUnit.SECONDS));
            assertEquals(2, provider.scopes.size());
            var scopeA = provider.scopes.getFirst();
            var scopeB = provider.scopes.getLast();
            assertNotSame(scopeA, scopeB);

            var stoppedA = runA.stop();
            releaseA.countDown();
            assertEquals(RunOutcome.Status.STOPPED, stoppedA.toCompletableFuture().get(5, TimeUnit.SECONDS).status());
            runA.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(List.of("open transport", "open a", "close a", "close transport"), scopeA.events);
            assertEquals(List.of("open transport", "open b"), scopeB.events);
            assertFalse(runB.outcome().toCompletableFuture().isDone());

            releaseB.countDown();
            var resultB = runB.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(RunOutcome.Status.COMPLETED, resultB.status());
            assertEquals(1, resultB.actionCounts().succeeded());
            runB.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(List.of("open transport", "open a", "close a", "close transport"), scopeA.events);
            assertEquals(List.of("open transport", "open b", "use b", "close b", "close transport"), scopeB.events);
        } finally {
            releaseA.countDown();
            releaseB.countDown();
        }
    }

    private static RunHandle startHeldRun(Bootstrap bootstrap, String name, CountDownLatch entered,
            CountDownLatch release)
            throws Exception {
        return bootstrap.start(plan(user -> action("hold-client", context -> {
            var client = context.client(name, RecordingClient.class);
            entered.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            if (name.equals("b")) {
                client.use();
            }
            return true;
        })), List.of(new ClientSpec<>(name, "recording", RecordingClient.class, 1)));
    }

    private static ClientSpec<String, Integer> spec(String name, int settings) {
        return new ClientSpec<>(name, "fake", String.class, settings);
    }

    private static Bootstrap bootstrap(Fake provider) {
        return new Bootstrap(new Runner(), ProviderCatalog.of(provider));
    }

    private static RunPlan plan(io.blaster.api.Scenario script) {
        return new RunPlan(List.of(new ScenarioPlan("demo", script)), new RunSettings("demo", 1));
    }

    private static final class RecordingProvider implements ProtocolProvider<RecordingClient, Integer> {
        final List<RecordingScope> scopes = new CopyOnWriteArrayList<>();

        public String id() {
            return "recording";
        }

        public Class<RecordingClient> clientType() {
            return RecordingClient.class;
        }

        public Class<Integer> settingsType() {
            return Integer.class;
        }

        public void validate(Integer settings) {
        }

        public TransportScope<RecordingClient, Integer> openTransport() {
            var scope = new RecordingScope();
            scopes.add(scope);
            return scope;
        }
    }

    private static final class RecordingScope implements TransportScope<RecordingClient, Integer> {
        final List<String> events = new CopyOnWriteArrayList<>(List.of("open transport"));

        public ClientHandle<RecordingClient> openClient(String name, Integer settings) {
            events.add("open " + name);
            return new ClientHandle<>(new RecordingClient(name, events), () -> events.add("close " + name));
        }

        public void close() {
            events.add("close transport");
        }
    }

    private record RecordingClient(String name, List<String> events) {
        void use() {
            assertFalse(events.contains("close " + name));
            assertFalse(events.contains("close transport"));
            events.add("use " + name);
        }
    }

    private static final class Fake implements ProtocolProvider<String, Integer> {
        final List<String> events = new ArrayList<>();
        final IOException failure = new IOException("Cannot open second client");

        public String id() {
            return "fake";
        }
        public Class<String> clientType() {
            return String.class;
        }
        public Class<Integer> settingsType() {
            return Integer.class;
        }
        public void validate(Integer settings) {
            if (settings < 0)
                throw new IllegalArgumentException("Invalid client settings");
        }
        public TransportScope<String, Integer> openTransport() {
            events.add("open transport");
            return new TransportScope<>() {
                public ClientHandle<String> openClient(String name, Integer settings) throws IOException {
                    events.add("open " + name);
                    if (name.equals("interrupted")) {
                        Thread.currentThread().interrupt();
                        throw failure;
                    }
                    if (name.equals("broken")) {
                        events.add("close partial broken");
                        throw failure;
                    }
                    return new ClientHandle<>(name + settings, () -> events.add("close " + name));
                }
                public void close() {
                    events.add("close transport");
                }
            };
        }
    }
}
