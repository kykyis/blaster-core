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

import io.blaster.api.context.UserContext;
import io.blaster.api.data.DataPool;
import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.api.state.SharedState;
import io.blaster.api.state.StateScope;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.lifecycle.Lifecycle;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class ScopedPoolsRunTest {
    private static final DataSchema SCHEMA = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void scenarioClosesEarlyWhileItsNeighborCanStillReadTheTestPool(boolean scopedPool) throws Exception {
        var clock = new ManualDeadlineTimer();
        var enteredShort = new CountDownLatch(1);
        var enteredLong = new CountDownLatch(1);
        var releaseShort = new CountDownLatch(1);
        var shortClosed = new CountDownLatch(1);
        var teardown = new CountDownLatch(1);
        var longRead = new CountDownLatch(1);

        var shortState = new AtomicReference<SharedState.Counter>();
        var teardownReads = new AtomicInteger();
        var scopesOpened = new AtomicInteger();
        var commonClosed = new AtomicInteger();
        var firstPool = new AtomicReference<DataPool>();

        var shortScenario = shortScenario(scopedPool, firstPool, enteredShort, releaseShort, shortState,
                teardownReads, teardown);
        var longScenario = neighborScenario(scopedPool, longRead, enteredLong, teardown, teardownReads, shortClosed,
                firstPool, shortState, commonClosed);

        var plan = RunPlan.scheduled(List.of(shortScenario, longScenario), List.of(
                ScenarioSchedule.closed("short", new ClosedProfile(1, 1, Duration.ofNanos(100))),
                ScenarioSchedule.closed("long", new ClosedProfile(1, 1, Duration.ofNanos(1_000)))), 2);
        var local = localPool(scopesOpened, shortClosed);
        var common = new TestPool("common", SCHEMA, () -> rows(commonClosed::incrementAndGet));

        var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
        var handle = runner.start(plan, new ResourceScope(), Map.of(),
                scopedPool ? List.of(local, common) : List.of(common), run -> {
                });

        try {
            RunFixtures.await(enteredShort);
            RunFixtures.await(enteredLong);
            assertEquals(scopedPool ? 2 : 0, scopesOpened.get());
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
        var first = runner.start(plan, new ResourceScope(), Map.of(), List.of(pool), run -> {
        });
        var second = runner.start(plan, new ResourceScope(), Map.of(), List.of(pool), run -> {
        });

        for (var run : List.of(first, second,
                runner.start(plan, new ResourceScope(), Map.of(), List.of(pool), started -> {
                }))) {
            var result = RunFixtures.result(run);
            assertNull(result.failure());
            assertEquals(2, result.actionCounts().succeeded());
            run.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
        assertEquals(6, opened.get());
        assertEquals(6, closed.get());
    }

    private static TestPool localPool(AtomicInteger scopesOpened, CountDownLatch shortClosed) {
        return TestPool.scoped("local", SCHEMA, seed -> {
            scopesOpened.incrementAndGet();
            return rows(() -> {
                if (seed.owner().equals("short")) {
                    shortClosed.countDown();
                }
            });
        }, PoolOptions.SEQUENTIAL, new DataSeed(0, "local", "SCENARIO"), StateScope.SCENARIO, Set.of("short", "long"));
    }

    private static void awaitClosed(SharedState.Counter counter) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            try {
                counter.get();
            } catch (IllegalStateException closed) {
                return;
            }
            Thread.sleep(1);
        } while (System.nanoTime() - until < 0);
        fail("Scenario state remains accessible after teardown");
    }

    private static DataCursor rows(Runnable close) {
        return new DataCursor() {
            private int index;

            public Optional<DataRow> read() {
                return ++index <= 2 ? Optional.of(DataRow.of(SCHEMA, (long) index)) : Optional.empty();
            }

            public void close() {
                close.run();
            }
        };
    }

    private static ScenarioPlan shortScenario(boolean scopedPool, AtomicReference<DataPool> firstPool,
            CountDownLatch enteredShort, CountDownLatch releaseShort, AtomicReference<SharedState.Counter> shortState,
            AtomicInteger teardownReads, CountDownLatch teardown) {
        return new ScenarioPlan("short", context -> action("short", user -> {
            if (scopedPool) {
                firstPool.set(user.pool("local"));
            }
            assertEquals(1L, user.pool("common").next().orThrow().getLong("id"));
            enteredShort.countDown();
            RunFixtures.await(releaseShort);
            return null;
        }), new Lifecycle<>(scope -> {
            var counter = scope.vars().scope(StateScope.SCENARIO).counter("ready");
            counter.increment(1);
            shortState.set(counter);
        }, (scope, result) -> {
            teardownReads.set((int) scope.vars().scope(StateScope.SCENARIO).counter("ready").get());
            teardown.countDown();
        }), Lifecycle.none());
    }

    private static ScenarioPlan neighborScenario(boolean scopedPool, CountDownLatch longRead,
            CountDownLatch enteredLong,
            CountDownLatch teardown, AtomicInteger teardownReads, CountDownLatch shortClosed,
            AtomicReference<DataPool> firstPool, AtomicReference<SharedState.Counter> shortState,
            AtomicInteger commonClosed) {
        return new ScenarioPlan("long", context -> action("long", user -> {
            if (longRead.getCount() > 0) {
                enteredLong.countDown();
                RunFixtures.await(teardown);
                assertShortScenarioClosed(scopedPool, user, shortClosed, firstPool, shortState, teardownReads);

                assertEquals(0, commonClosed.get());
                assertEquals(2L, user.pool("common").next().orThrow().getLong("id"));
                longRead.countDown();
            }
            return null;
        }));
    }

    private static void assertShortScenarioClosed(boolean scopedPool, UserContext user, CountDownLatch shortClosed,
            AtomicReference<DataPool> firstPool, AtomicReference<SharedState.Counter> shortState,
            AtomicInteger teardownReads) throws InterruptedException {
        assertEquals(1, teardownReads.get());

        if (scopedPool) {
            RunFixtures.await(shortClosed);
            assertNotSame(firstPool.get(), user.pool("local"));
        }

        awaitClosed(shortState.get());
    }
}
