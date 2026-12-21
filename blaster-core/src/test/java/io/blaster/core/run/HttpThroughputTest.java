package io.blaster.core.run;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Chain.chain;
import static org.junit.jupiter.api.Assertions.*;

class HttpThroughputTest {
    @Test
    void includesGraceAndExcludesPreparationAndCleanup() throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var enteredLast = new CountDownLatch(1);
            var releaseLast = new CountDownLatch(1);

            var first = Action.measuredProtocolAction("http", "fast",
                    (user, invocation) -> ActionOutcome.success(true));
            var last = Action.measuredProtocolAction("http", "last", (user, invocation) -> {
                enteredLast.countDown();
                RunFixtures.await(releaseLast);
                return ActionOutcome.success(true);
            });
            var scenario = new ScenarioPlan("orders",
                    context -> chain(first).then(first).then(first).then(first).then(last));

            var hooks = timedLifecycle(clock);
            var settings = new RunSettings("orders", 1, 1, IterationPolicy.ONCE, null,
                    Duration.ofSeconds(1), Duration.ofMinutes(1));
            var handle = runner(clock).start(new RunPlan(List.of(scenario), settings, hooks));

            try {
                RunFixtures.await(enteredLast);
                clock.advance(Duration.ofSeconds(2).toNanos());
                handle.stop();
                clock.advance(Duration.ofMillis(500).toNanos());
            } finally {
                releaseLast.countDown();
            }

            var result = RunFixtures.result(handle);
            var metrics = result.httpMetrics();
            assertEquals(RunOutcome.Status.STOPPED, result.status());
            assertEquals(5, metrics.total().completed());
            assertEquals(Optional.of(Duration.ofMillis(2500)), metrics.windowDuration());
            assertEquals(2.0, metrics.throughput().orElseThrow());
            assertEquals(0.4, metrics.throughput(metrics.actions().get("last")).orElseThrow());
        }
    }

    @Test
    void distinguishesAbsentZeroAndPositiveWindows() throws Exception {
        var settings = new RunSettings("orders", 1);
        try (var clock = new ManualDeadlineTimer()) {
            var scenario = new ScenarioPlan("orders", user -> Action.action("work", context -> {
                clock.advance(1);
                return true;
            }));
            var metrics = RunFixtures.result(runner(clock).start(new RunPlan(List.of(scenario), settings)))
                    .httpMetrics();
            assertEquals(Optional.of(Duration.ofNanos(1)), metrics.windowDuration());
            assertEquals(0.0, metrics.throughput().orElseThrow());
        }
        try (var clock = new ManualDeadlineTimer()) {
            var scenario = new ScenarioPlan("orders", user -> Action.action("work", context -> true));
            var zero = RunFixtures.result(runner(clock).start(new RunPlan(List.of(scenario), settings))).httpMetrics();
            assertEquals(Optional.of(Duration.ZERO), zero.windowDuration());
            assertTrue(zero.throughput().isEmpty());
        }
        try (var clock = new ManualDeadlineTimer()) {
            var scenario = new ScenarioPlan("orders", user -> fail("Scenario must not run"));
            var hooks = new Lifecycle<ScopeContext, ScopeResult>(context -> {
                throw new IllegalStateException("Setup failed");
            }, (context, result) -> fail("Teardown must not run"));
            var failed = RunFixtures.result(runner(clock).start(new RunPlan(List.of(scenario), settings, hooks)));
            assertEquals(RunOutcome.Window.NOT_STARTED, failed.window());
            assertTrue(failed.httpMetrics().windowDuration().isEmpty());
            assertTrue(failed.httpMetrics().throughput().isEmpty());
        }
    }

    private static Runner runner(ManualDeadlineTimer clock) {
        return new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
    }

    private static Lifecycle<ScopeContext, ScopeResult> timedLifecycle(ManualDeadlineTimer clock) {
        return new Lifecycle<>(
                context -> clock.advance(Duration.ofSeconds(10).toNanos()),
                (context, result) -> clock.advance(Duration.ofSeconds(20).toNanos()));
    }
}
