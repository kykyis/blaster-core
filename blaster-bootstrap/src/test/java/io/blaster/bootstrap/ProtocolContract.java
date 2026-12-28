package io.blaster.bootstrap;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import io.blaster.api.action.Action;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.run.RunHandle;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.spi.ClientAccess;
import io.blaster.spi.ClientHandle;
import io.blaster.spi.ProtocolProvider;
import io.blaster.spi.ProviderCatalog;
import io.blaster.spi.TransportScope;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

abstract class ProtocolContract {
    enum Result {
        SUCCESS, CANCELLED, TIMED_OUT, CLOSED
    }

    interface Fixture extends AutoCloseable {
        ProtocolProvider<?, ?> provider();

        Object settings();

        Client open(String name) throws Exception;

        void closeTransport() throws Exception;

        default Client timedClient() throws Exception {
            return open("timed");
        }

        void deliverTimeout(Gate gate);

        default void awaitDelivery(Gate gate) throws InterruptedException {
        }

        @Override
        void close() throws Exception;
    }

    interface Client extends AutoCloseable {
        Result execute(Gate gate, Duration budget) throws Exception;

        @Override
        void close() throws Exception;
    }

    static final class Gate {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch delivered = new CountDownLatch(1);

        void awaitEntry() throws InterruptedException {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
        }

        void enter() throws InterruptedException {
            entered.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
        }

        void complete() {
            release.countDown();
        }
    }

    static final class Work {
        final FutureTask<Result> result;
        final Thread thread;

        Work(Client client, Gate gate, Duration budget) {
            result = new FutureTask<>(() -> client.execute(gate, budget));
            thread = Thread.ofVirtual().start(result);
        }

        Result await() throws Exception {
            return result.get(5, TimeUnit.SECONDS);
        }
    }

    private boolean exercised;

    abstract Fixture createFixture() throws Exception;

    private Fixture fixture() throws Exception {
        var fixture = createFixture();
        exercised = true;
        return fixture;
    }

    @AfterEach
    final void requireFixture() {
        assertTrue(exercised, "Each protocol contract group must exercise its fixture");
    }

    @Test
    void lifecycle() throws Exception {
        try (var fixture = fixture()) {
            assertEquals(ClientAccess.SHARED_CONCURRENT, fixture.provider().access());
            verifyRollback(fixture.provider(), fixture.settings());
        }
    }

    private static <C, S> void verifyRollback(ProtocolProvider<C, S> provider, Object settings) {
        var events = new ArrayList<String>();
        var opening = new IOException("second open");
        var closing = new IOException("first close");
        var wrapped = new ProtocolProvider<C, S>() {
            public String id() {
                return provider.id();
            }

            public Class<C> clientType() {
                return provider.clientType();
            }

            public Class<S> settingsType() {
                return provider.settingsType();
            }

            public TransportScope<C, S> openTransport() throws Exception {
                var transport = provider.openTransport();
                return new TransportScope<>() {
                    public ClientHandle<C> openClient(String name, S value) throws Exception {
                        var handle = transport.openClient(name, value);
                        events.add("open " + name);

                        if (name.equals("second")) {
                            handle.close();
                            events.add("close second");
                            throw opening;
                        }

                        return new ClientHandle<>(handle.client(), () -> {
                            handle.close();
                            events.add("close first");
                            throw closing;
                        });
                    }

                    public void close() throws Exception {
                        transport.close();
                        events.add("close transport");
                    }
                };
            }
        };
        var scenario = new ScenarioPlan("unused", user -> fail());
        var plan = new RunPlan(List.of(scenario), new RunSettings("unused", 1));
        var type = provider.clientType();
        var specs = List.of(new ClientSpec<>("first", provider.id(), type, settings),
                new ClientSpec<>("second", provider.id(), type, settings));

        var failure = assertThrows(IOException.class, () -> new Bootstrap(new Runner(), ProviderCatalog.of(wrapped))
                .start(plan, specs));

        assertSame(opening, failure);
        assertEquals(List.of(closing), List.of(failure.getSuppressed()));
        assertEquals(List.of("open first", "open second", "close second", "close first", "close transport"), events);
    }

    @Test
    void concurrency() throws Exception {
        try (var fixture = fixture(); var first = fixture.open("first"); var second = fixture.open("second")) {
            var held = new Gate();
            var peer = new Gate();
            var shared = new Gate();
            var one = new Work(first, held, null);
            var two = new Work(second, peer, null);
            var three = new Work(first, shared, null);

            try {
                held.awaitEntry();
                peer.awaitEntry();
                shared.awaitEntry();
                one.thread.interrupt();
                assertEquals(Result.CANCELLED, one.await());
                assertFalse(two.result.isDone());
                assertFalse(three.result.isDone());
            } finally {
                held.complete();
                peer.complete();
                shared.complete();
            }

            assertEquals(Result.SUCCESS, two.await());
            assertEquals(Result.SUCCESS, three.await());
        }
    }

    @Test
    void cancellation() throws Exception {
        try (var fixture = fixture(); var client = fixture.open("client")) {
            verifyStopBeforeAdmission(client);

            var held = new Gate();
            var work = new Work(client, held, null);

            try {
                held.awaitEntry();
                work.thread.interrupt();
                assertEquals(Result.CANCELLED, work.await());
            } finally {
                held.complete();
            }
            fixture.awaitDelivery(held);

            var completed = new Gate();
            completed.complete();
            var success = new Work(client, completed, null);
            assertEquals(Result.SUCCESS, success.await());
            success.thread.interrupt();

            assertEquals(Result.SUCCESS, success.await());
            assertEquals(Result.CANCELLED, work.await());
        }
    }

    private static void verifyStopBeforeAdmission(Client client) throws Exception {
        var skipped = new Gate();
        skipped.complete();
        var scenario = new ScenarioPlan("stopped",
                context -> Action.action("probe", user -> client.execute(skipped, null)));
        var plan = new RunPlan(List.of(scenario), new RunSettings("stopped", 1));

        var handle = new Runner().start(plan, new ResourceScope(), Map.of(), RunHandle::stop);
        var outcome = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(RunOutcome.Status.STOPPED, outcome.status());
        assertEquals(0, outcome.actionCounts().total());
        assertEquals(1, skipped.entered.getCount());
    }

    @Test
    void timeout() throws Exception {
        try (var fixture = fixture(); var client = fixture.timedClient()) {
            var expired = new Gate();
            expired.complete();
            assertEquals(Result.TIMED_OUT, client.execute(expired, Duration.ZERO));
            assertEquals(1, expired.entered.getCount());

            var held = new Gate();
            var work = new Work(client, held, Duration.ofSeconds(30));

            try {
                held.awaitEntry();
                fixture.deliverTimeout(held);
                assertEquals(Result.TIMED_OUT, work.await());
            } finally {
                held.complete();
            }
            fixture.awaitDelivery(held);

            var completed = new Gate();
            completed.complete();
            assertEquals(Result.SUCCESS, client.execute(completed, Duration.ofSeconds(5)));
        }
    }

    @Test
    void resources() throws Exception {
        try (var fixture = fixture()) {
            var first = fixture.open("first");
            var second = fixture.open("second");
            first.close();

            var gate = new Gate();
            gate.complete();
            assertEquals(Result.CLOSED, first.execute(gate, null));
            assertEquals(Result.SUCCESS, second.execute(gate, null));

            second.close();
            fixture.closeTransport();
        }
    }
}
