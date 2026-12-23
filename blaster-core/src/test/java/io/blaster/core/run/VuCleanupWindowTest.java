package io.blaster.core.run;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.api.context.UserContext;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.core.run.result.VuResult;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VuCleanupWindowTest {
    private static final Duration ACTIVE = Duration.ofMillis(100);
    private static final Duration CLEANUP = Duration.ofMillis(900);

    @Test
    void excludesVirtualUserTeardownFromThroughputOnNormalExit() throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var handle = runner(clock).start(plan(clock, () -> clock.advance(CLEANUP.toNanos())));
            var result = RunFixtures.result(handle);
            handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);

            assertEquals(RunOutcome.Status.COMPLETED, result.status());
            assertWindow(result);
        }
    }

    @Test
    void keepsTheClosedWorkingWindowAndRetainsResourcesDuringDeferredUserCleanup() throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var cleaning = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var closed = new AtomicBoolean();
            var resources = new ResourceScope();
            resources.register(() -> closed.set(true));

            var handle = runner(clock).start(plan(clock, () -> {
                cleaning.countDown();
                RunFixtures.await(release);
            }), resources);

            RunOutcome result;
            try {
                RunFixtures.await(cleaning);
                handle.stop();
                deliverStopDeadlines(clock);

                result = RunFixtures.result(handle);
                assertEquals(RunOutcome.Status.STOP_INCOMPLETE, result.status());
                assertEquals(RunOutcome.PendingStage.CLEANUP, result.pendingStage());
                assertEquals(List.of(1L), result.pendingUsers());
                assertWindow(result);
                assertFalse(closed.get());
                assertFalse(handle.cleanup().toCompletableFuture().isDone());
            } finally {
                release.countDown();
            }

            handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);

            assertTrue(closed.get());
            assertSame(result, RunFixtures.result(handle));
        }
    }

    private static void deliverStopDeadlines(ManualDeadlineTimer clock) {
        clock.advance(CLEANUP.toNanos());

        while (clock.runNextReady()) {
            // Deliver both stop deadlines.
        }
    }

    private static RunPlan plan(ManualDeadlineTimer clock, Runnable teardown) {
        var hooks = new Lifecycle<UserContext, VuResult>(user -> {
        }, (user, result) -> teardown.run());
        var scenario = new ScenarioPlan("work", user -> Action.measuredProtocolAction("http", "work",
                (context, invocation) -> {
                    clock.advance(ACTIVE.toNanos());
                    return ActionOutcome.success(true);
                }), Lifecycle.none(), hooks);
        return new RunPlan(List.of(scenario), new RunSettings("work", 1, 1, IterationPolicy.ONCE, null,
                Duration.ZERO, Duration.ofMillis(10)));
    }

    private static Runner runner(ManualDeadlineTimer clock) {
        return new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
    }

    private static void assertWindow(RunOutcome result) {
        assertEquals(RunOutcome.Window.COMPLETE, result.window());
        assertEquals(Optional.of(ACTIVE), result.httpMetrics().windowDuration());
        assertEquals(1, result.httpMetrics().total().completed());
        assertEquals(10.0, result.httpMetrics().throughput().orElseThrow());
    }
}
