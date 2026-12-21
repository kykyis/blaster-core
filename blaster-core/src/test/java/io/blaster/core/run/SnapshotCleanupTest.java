package io.blaster.core.run;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.api.data.DataPool;
import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.api.data.PoolResult;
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

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class SnapshotCleanupTest {
    private static final DataSchema SCHEMA = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));

    @ParameterizedTest
    @EnumSource(value = Strategy.class, names = {"RANDOM", "EXCLUSIVE"})
    void ordinaryCleanupReleasesTheRows(Strategy strategy) throws Exception {
        verifyCleanup(strategy, false);
    }

    @ParameterizedTest
    @EnumSource(value = Strategy.class, names = {"RANDOM", "EXCLUSIVE"})
    void deferredCleanupReleasesTheRows(Strategy strategy) throws Exception {
        verifyCleanup(strategy, true);
    }

    private void verifyCleanup(Strategy strategy, boolean deferred) throws Exception {
        var clock = new ManualDeadlineTimer();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(deferred ? 1 : 0);
        var queue = new ReferenceQueue<DataRow>();
        var loaded = new AtomicReference<WeakReference<DataRow>>();
        var savedPool = new AtomicReference<DataPool>();
        var pool = new TestPool("ids", SCHEMA, () -> new DataCursor() {
            @Override
            public Optional<DataRow> read() {
                if (loaded.get() != null) {
                    return Optional.empty();
                }
                var row = DataRow.of(SCHEMA, 9L);
                loaded.set(new WeakReference<>(row, queue));
                return Optional.of(row);
            }

            @Override
            public void close() {
            }
        }, new PoolOptions(strategy), new DataSeed(0, "ids", "TEST"));

        var scenario = new ScenarioPlan("work", context -> action("hold", user -> {
            savedPool.set(user.pool("ids"));
            entered.countDown();
            awaitRelease(release);
            return null;
        }));
        var settings = new RunSettings("work", 1, 1, IterationPolicy.ONCE, null, Duration.ZERO, Duration.ofNanos(10));

        var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
        var handle = runner.start(new RunPlan(List.of(scenario), settings), new ResourceScope(), Map.of(),
                List.of(pool), run -> {
                });

        RunOutcome outcome;
        try {
            RunFixtures.await(entered);
            if (deferred) {
                handle.stop();
                clock.advance(10);
                while (clock.runNextReady()) {
                    // Deliver both stop deadlines.
                }
            }

            outcome = assertPublishedOutcome(handle, deferred, loaded);
        } finally {
            release.countDown();
        }

        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertSame(outcome, RunFixtures.result(handle));
        assertRowsReleased(strategy, savedPool, queue, loaded, handle);
    }

    private static void awaitRelease(CountDownLatch release) {
        while (true) {
            try {
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return;
            } catch (InterruptedException stopped) {
                // Hold the user until the test observes the partial result.
            }
        }
    }

    private static RunOutcome assertPublishedOutcome(RunHandle handle, boolean deferred,
            AtomicReference<WeakReference<DataRow>> loaded) throws Exception {
        var outcome = RunFixtures.result(handle);
        assertEquals(deferred ? RunOutcome.Status.STOP_INCOMPLETE : RunOutcome.Status.COMPLETED, outcome.status());
        if (deferred) {
            assertFalse(handle.cleanup().toCompletableFuture().isDone());
            assertFalse(loaded.get().refersTo(null));
        }

        return outcome;
    }

    private static void assertRowsReleased(Strategy strategy, AtomicReference<DataPool> savedPool,
            ReferenceQueue<DataRow> queue, AtomicReference<WeakReference<DataRow>> loaded, RunHandle handle)
            throws InterruptedException {
        if (strategy == Strategy.RANDOM) {
            assertEquals(new PoolResult.Unavailable("ids", PoolResult.Reason.CLOSED), savedPool.get().next());
        }

        try {
            collect(queue, loaded.get());
        } finally {
            Reference.reachabilityFence(savedPool);
            Reference.reachabilityFence(handle);
        }
    }

    private static void collect(ReferenceQueue<DataRow> queue, WeakReference<DataRow> row) throws InterruptedException {
        for (int attempt = 0; attempt < 20; attempt++) {
            System.gc();
            if (queue.remove(100) == row) {
                return;
            }
        }
        fail("The closed pool retained its snapshot row");
    }
}
