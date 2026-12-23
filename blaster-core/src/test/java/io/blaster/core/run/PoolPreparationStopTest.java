package io.blaster.core.run;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.state.StateScope;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.PoolOptions;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.TestPool;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataSeed;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.*;

class PoolPreparationStopTest {
    @ParameterizedTest
    @EnumSource(value = StateScope.class, names = {"TEST", "WORKER", "SCENARIO"})
    void gracefulStopDuringOpenSkipsRemainingPoolsAndHooks(StateScope scope) throws Exception {
        var clock = new ManualDeadlineTimer();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var firstCloses = new AtomicInteger();
        var secondOpens = new AtomicInteger();
        var hooks = new AtomicInteger();
        var flags = new Lifecycle<ScopeContext, ScopeResult>(
                context -> hooks.incrementAndGet(), (context, result) -> hooks.incrementAndGet());

        var first = blockingPool(scope, entered, release, firstCloses);
        var second = pool("second", scope, PoolOptions.SEQUENTIAL, seed -> {
            secondOpens.incrementAndGet();
            return fail("Stop must not open the next cursor");
        });

        var scenario = new ScenarioPlan("work", user -> fail("No iteration expected"), flags, Lifecycle.none());
        var settings = new RunSettings("work", 1, 1, IterationPolicy.ONCE, null, Duration.ofSeconds(5),
                Duration.ofSeconds(1));
        var plan = new RunPlan(List.of(scenario), settings, scope == StateScope.SCENARIO ? Lifecycle.none() : flags);
        var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
        var handle = runner.start(plan, new ResourceScope(), Map.of(), List.of(first, second), run -> {
        });

        try {
            RunFixtures.await(entered);
            handle.stop();
            assertEquals(0, firstCloses.get());
        } finally {
            release.countDown();
        }
        var result = RunFixtures.result(handle);
        assertEquals(RunOutcome.Status.STOPPED, result.status());
        assertEquals(RunOutcome.Window.NOT_STARTED, result.window());
        assertNull(result.failure());

        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(1, firstCloses.get());
        assertEquals(0, secondOpens.get());
        assertEquals(0, hooks.get());
    }

    private static TestPool blockingPool(StateScope scope, CountDownLatch entered, CountDownLatch release,
            AtomicInteger closes) {
        return pool("first", scope, new PoolOptions(PoolOptions.Strategy.RANDOM), seed -> {
            entered.countDown();
            RunFixtures.await(release);
            return new DataCursor() {
                public Optional<DataRow> read() {
                    return fail("No reads expected");
                }

                public void close() {
                    closes.incrementAndGet();
                }
            };
        });
    }

    private static TestPool pool(String name, StateScope scope, PoolOptions options,
            TestPool.ScopedCursorFactory factory) {
        return TestPool.scoped(name, new DataSchema(List.of()), factory, options,
                new DataSeed(0, name, scope.name()), scope, Set.of("work"));
    }
}
