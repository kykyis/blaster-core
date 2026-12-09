package io.blaster.core.run;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.api.data.DataPool;
import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.api.state.StateScope;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.PoolOptions;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.plan.TestPool;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataSeed;
import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class ScopedPoolsRunTest {
    private static final DataSchema SCHEMA = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));

    @Test
    void scenarioPoolClosesEarlyWhileItsNeighborCanStillReadTheTestPool() throws Exception {
        var clock = new ManualDeadlineTimer();
        var enteredShort = new CountDownLatch(1);
        var enteredLong = new CountDownLatch(1);
        var releaseShort = new CountDownLatch(1);
        var shortClosed = new CountDownLatch(1);
        var longRead = new CountDownLatch(1);
        var scopesOpened = new AtomicInteger();
        var commonClosed = new AtomicInteger();
        var firstPool = new AtomicReference<DataPool>();

        var shortScenario = new ScenarioPlan("short", context -> action("short", user -> {
            firstPool.set(user.pool("local"));
            assertEquals(1L, user.pool("common").next().orThrow().getLong("id"));
            enteredShort.countDown();
            RunFixtures.await(releaseShort);
            return null;
        }));
        var longScenario = new ScenarioPlan("long", context -> action("long", user -> {
            if (longRead.getCount() > 0) {
                enteredLong.countDown();
                RunFixtures.await(shortClosed);
                assertNotSame(firstPool.get(), user.pool("local"));
                assertEquals(0, commonClosed.get());
                assertEquals(2L, user.pool("common").next().orThrow().getLong("id"));
                longRead.countDown();
            }
            return null;
        }));
        var plan = RunPlan.scheduled(List.of(shortScenario, longScenario), List.of(
                ScenarioSchedule.closed("short", new ClosedProfile(1, 1, Duration.ofNanos(100))),
                ScenarioSchedule.closed("long", new ClosedProfile(1, 1, Duration.ofNanos(1_000)))), 2);
        var local = TestPool.scoped("local", SCHEMA, seed -> {
            scopesOpened.incrementAndGet();
            return rows(() -> {
                if (seed.owner().equals("short")) {
                    shortClosed.countDown();
                }
            });
        }, PoolOptions.SEQUENTIAL, new DataSeed(0, "local", "SCENARIO"), StateScope.SCENARIO, Set.of("short", "long"));
        var common = new TestPool("common", SCHEMA, () -> rows(commonClosed::incrementAndGet));
        var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
        var handle = runner.start(plan, new ResourceScope(), Map.of(), List.of(local, common), run -> {});
        try {
            RunFixtures.await(enteredShort);
            RunFixtures.await(enteredLong);
            assertEquals(2, scopesOpened.get());
            clock.advance(100);
        } finally {
            releaseShort.countDown();
        }
        RunFixtures.await(longRead);
        clock.advance(900);
        while (clock.runNextReady()) {
            // Deliver the end of the remaining lane.
        }
        var result = RunFixtures.result(handle);
        assertEquals(RunOutcome.Status.COMPLETED, result.status());
        assertEquals(0, result.actionCounts().failed());
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(1, commonClosed.get());
    }

    @Test
    void eachUserAndEachRunReceiveAnIndependentCursor() throws Exception {
        var opened = new AtomicInteger();
        var closed = new AtomicInteger();
        var scenario = new ScenarioPlan("users", context -> action("read", user -> {
            assertEquals(1L, user.pool("personal").next().orThrow().getLong("id"));
            return null;
        }));
        var plan = new RunPlan(List.of(scenario), new RunSettings("users", 2));
        var pool = TestPool.scoped("personal", SCHEMA, seed -> {
            opened.incrementAndGet();
            return rows(closed::incrementAndGet);
        }, PoolOptions.SEQUENTIAL, new DataSeed(0, "personal", "USER"), StateScope.USER, Set.of("users"));
        var runner = new Runner();
        var first = runner.start(plan, new ResourceScope(), Map.of(), List.of(pool), run -> {});
        var second = runner.start(plan, new ResourceScope(), Map.of(), List.of(pool), run -> {});
        for (var run : List.of(first, second, runner.start(plan, new ResourceScope(), Map.of(), List.of(pool), started -> {}))) {
            var result = RunFixtures.result(run);
            assertNull(result.failure());
            assertEquals(2, result.actionCounts().succeeded());
            run.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
        assertEquals(6, opened.get());
        assertEquals(6, closed.get());
    }

    private static DataCursor rows(Runnable close) {
        return new DataCursor() {
            private int index;
            public Optional<DataRow> read() {
                return ++index <= 2 ? Optional.of(DataRow.of(SCHEMA, (long) index)) : Optional.empty();
            }
            public void close() { close.run(); }
        };
    }
}
