package io.blaster.core.run;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.api.data.DataLease;
import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.PoolOptions;
import io.blaster.core.run.plan.PoolOptions.Strategy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.TestPool;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataSeed;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class PoolStopTest {
    private static final DataSchema SCHEMA = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));

    @Test
    void publishesPartialStopAndClosesSourceOnlyAfterItsReadExits() throws Exception {
        var clock = new ManualDeadlineTimer();
        var entered = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var reading = new AtomicInteger();
        var closes = new AtomicInteger();

        var held = new AtomicReference<DataLease>();
        var acquiring = new CountDownLatch(1);
        var source = blockingSource(entered, cancelled, interrupted, release, reading, closes);

        var settings = new RunSettings("orders", 1, 1, IterationPolicy.ONCE, null, Duration.ZERO, Duration.ofNanos(10));
        var pools = pools(source);
        var scenario = acquiringScenario(held, acquiring);

        var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
        var handle = runner.start(new RunPlan(List.of(scenario), settings), new ResourceScope(), Map.of(), pools,
                run -> {
                });

        RunOutcome partial;
        try {
            RunFixtures.await(entered);
            RunFixtures.await(acquiring);
            handle.stop();
            assertTrue(clock.runNextReady());
            RunFixtures.await(cancelled);
            RunFixtures.await(interrupted);

            clock.advance(10);
            assertTrue(clock.runNextReady());
            partial = RunFixtures.result(handle);
            assertEquals(RunOutcome.Status.STOP_INCOMPLETE, partial.status());
            assertFalse(handle.cleanup().toCompletableFuture().isDone());
            assertEquals(0, closes.get());
        } finally {
            release.countDown();
        }

        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(1, closes.get());
        assertFalse(held.get().active());
        assertSame(partial, RunFixtures.result(handle));
    }

    private static ScenarioPlan acquiringScenario(AtomicReference<DataLease> held, CountDownLatch acquiring) {
        return new ScenarioPlan("orders", context -> action("acquire", user -> {
            held.set(user.acquire("ids").orThrow());
            acquiring.countDown();
            return user.acquire("ids").orThrow();
        }));
    }

    private static List<TestPool> pools(DataCursor source) {
        var prefetched = new PoolOptions(Strategy.SEQUENTIAL, 10, 100, null, null, false, null, null,
                new PoolOptions.Prefetch(1, 1, 8, 8));
        var exclusive = new PoolOptions(Strategy.EXCLUSIVE, 10, 100, null, null, false,
                new PoolOptions.Wait(1, Duration.ofNanos(1_000)), Duration.ofNanos(10_000));
        return List.of(new TestPool("rows", SCHEMA, () -> source, prefetched, new DataSeed(0, "rows", "TEST")),
                new TestPool("ids", SCHEMA, PoolStopTest::oneRow, exclusive, new DataSeed(0, "ids", "TEST")));
    }

    private static DataCursor oneRow() {
        return new DataCursor() {
            private boolean eof;

            public Optional<DataRow> read() {
                if (eof) {
                    return Optional.empty();
                }
                eof = true;
                return Optional.of(DataRow.of(SCHEMA, 1L));
            }

            public void close() {
            }
        };
    }

    private static DataCursor blockingSource(CountDownLatch entered, CountDownLatch cancelled,
            CountDownLatch interrupted, CountDownLatch release, AtomicInteger reading, AtomicInteger closes) {
        return new DataCursor() {
            public Optional<DataRow> read() {
                reading.incrementAndGet();
                entered.countDown();
                try {
                    while (true) {
                        try {
                            assertTrue(release.await(5, TimeUnit.SECONDS));
                            return Optional.empty();
                        } catch (InterruptedException retry) {
                            interrupted.countDown();
                        }
                    }
                } finally {
                    reading.decrementAndGet();
                }
            }

            public void requestCancel() {
                cancelled.countDown();
            }

            public void close() {
                assertEquals(0, reading.get());
                closes.incrementAndGet();
            }
        };
    }
}
