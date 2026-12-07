package io.blaster.core.run;

import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.internal.runtime.RunControl;
import io.blaster.core.internal.runtime.VirtualUser;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.core.run.result.VuResult;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import static io.blaster.api.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class DeferredCleanupTest {
    @Test
    void publishesPartialOutcomeAndKeepsResourcesUntilTheUserExits() throws Exception {
        var clock = new ManualDeadlineTimer();
        var entered = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closed = new AtomicInteger();
        var resources = new ResourceScope();
        resources.register(closed::incrementAndGet);
        var scenario = new ScenarioPlan("orders", context -> action("wait", user -> {
            entered.countDown();
            while (true) {
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    return null;
                } catch (InterruptedException exception) {
                    interrupted.countDown();
                }
            }
        }));
        var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
        var handle = runner.start(new RunPlan(List.of(scenario), settings()), resources);

        RunOutcome partial;
        try {
            RunnerStopTest.await(entered);
            handle.stop();
            assertTrue(clock.runNextReady());
            RunnerStopTest.await(interrupted);
            clock.advance(10);
            assertTrue(clock.runNextReady());
            partial = RunnerStopTest.result(handle);

            assertEquals(RunOutcome.Status.STOP_INCOMPLETE, partial.status());
            assertEquals(RunOutcome.Window.PARTIAL, partial.window());
            assertEquals(RunOutcome.PendingStage.VIRTUAL_USERS, partial.pendingStage());
            assertEquals(List.of(1L), partial.pendingUsers());
            assertFalse(handle.cleanup().toCompletableFuture().isDone());
            assertEquals(0, closed.get());
        } finally {
            release.countDown();
        }
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(1, closed.get());
        assertSame(partial, RunnerStopTest.result(handle));
        assertTrue(partial.users().isEmpty());
    }

    @Test
    void delayedCleanupKeepsACompleteWindow() throws Exception {
        var clock = new ManualDeadlineTimer();
        var cleaning = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var scenario = new ScenarioPlan("orders", context -> action("pass", user -> true));
        var hooks = new Lifecycle<ScopeContext, ScopeResult>(context -> {}, (context, result) -> {
            cleaning.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
        });
        var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
        var handle = runner.start(new RunPlan(List.of(scenario), settings(), hooks));
        try {
            RunnerStopTest.await(cleaning);
            handle.stop();
            clock.advance(10);
            while (clock.runNextReady()) {
                // Deliver both stop deadlines.
            }
            var result = RunnerStopTest.result(handle);
            assertEquals(RunOutcome.Status.STOP_INCOMPLETE, result.status());
            assertEquals(RunOutcome.Window.COMPLETE, result.window());
            assertEquals(RunOutcome.PendingStage.CLEANUP, result.pendingStage());
            assertTrue(result.pendingUsers().isEmpty());
            assertEquals(1, result.users().size());
            assertFalse(handle.cleanup().toCompletableFuture().isDone());
        } finally {
            release.countDown();
        }
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    void freezesBeforeConfirmingAnExitAtTheSameTime() throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var control = new RunControl(UUID.randomUUID(), 1, clock.clock, clock, 0, 10);
            var handle = new RunHandle(control::stop);
            control.attach(handle::publish);
            assertTrue(control.openWindow());
            var completed = new VuResult(VuResult.Status.COMPLETED, null, List.of(), List.of(), null);
            var launch = control.slots().launch("orders", user -> new VirtualUser<>(user, () -> completed));
            assertTrue(launch.user().join(Duration.ofSeconds(5)));

            handle.stop();
            clock.advance(10);
            control.confirmExit(launch.id(), launch.user(), completed);
            var result = RunnerStopTest.result(handle);
            assertEquals(List.of(1L), result.pendingUsers());
            assertEquals(RunOutcome.Window.PARTIAL, result.window());
        }
    }

    private static RunSettings settings() {
        return new RunSettings("orders", 1, 1, IterationPolicy.ONCE, null, Duration.ZERO, Duration.ofNanos(10));
    }
}
