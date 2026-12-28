package io.blaster.core.run;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.core.internal.execution.ActionObserver.Status;
import io.blaster.core.internal.runtime.RunControl;
import io.blaster.core.internal.runtime.VirtualUser;
import io.blaster.core.internal.runtime.VuAdmission;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.OperationKey;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.core.run.result.VuResult;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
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

        var scenario = new ScenarioPlan("orders",
                context -> Action.measuredProtocolAction("controlled", "wait", (user, invocation) -> {
                    entered.countDown();
                    awaitReleaseIgnoringInterrupts(release, interrupted);
                    return ActionOutcome.success("late");
                }));
        var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
        var handle = runner.start(new RunPlan(List.of(scenario), settings()), resources);

        RunOutcome partial;
        try {
            RunFixtures.await(entered);
            handle.stop();
            assertTrue(clock.runNextReady());
            RunFixtures.await(interrupted);
            clock.advance(10);
            assertTrue(clock.runNextReady());
            partial = RunFixtures.result(handle);

            assertPending(partial);
            assertFalse(handle.cleanup().toCompletableFuture().isDone());
            assertEquals(0, closed.get());
        } finally {
            release.countDown();
        }

        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(1, closed.get());
        assertSame(partial, RunFixtures.result(handle));
        assertTrue(partial.users().isEmpty());
        assertPending(partial);
    }

    private static void assertPending(RunOutcome partial) {
        assertEquals(RunOutcome.Status.STOP_INCOMPLETE, partial.status());
        assertEquals(RunOutcome.Window.PARTIAL, partial.window());
        assertEquals(RunOutcome.PendingStage.VIRTUAL_USERS, partial.pendingStage());
        assertEquals(List.of(1L), partial.pendingUsers());
        assertTrue(partial.httpMetrics().actions().isEmpty());

        var key = new OperationKey("controlled", "wait");
        assertThrows(UnsupportedOperationException.class, () -> partial.operations().clear());
        assertEquals(1, partial.operations().get(key).unfinished());
        assertEquals(0, partial.operations().get(key).completed());
        assertEquals(0, partial.operations().get(key).latency().count());
    }

    @Test
    void delayedCleanupKeepsACompleteWindow() throws Exception {
        var clock = new ManualDeadlineTimer();
        var cleaning = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var scenario = new ScenarioPlan("orders", context -> action("pass", user -> true));
        var hooks = new Lifecycle<ScopeContext, ScopeResult>(context -> {
        }, (context, result) -> {
            cleaning.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
        });
        var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
        var handle = runner.start(new RunPlan(List.of(scenario), settings(), hooks));
        try {
            RunFixtures.await(cleaning);
            handle.stop();
            clock.advance(10);
            while (clock.runNextReady()) {
                // Deliver both stop deadlines.
            }
            var result = RunFixtures.result(handle);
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
            var outcome = new CompletableFuture<RunOutcome>();
            control.attach(outcome::complete);
            assertTrue(control.openWindow());

            var completed = new VuResult(VuResult.Status.COMPLETED, null, List.of(), List.of(), null);
            var launch = control.slots().launch("orders", user -> new VirtualUser<>(user, () -> completed));
            assertTrue(launch.user().join(Duration.ofSeconds(5)));

            control.stop();
            clock.advance(10);
            control.confirmExit(launch.id(), launch.user(), completed);
            var result = outcome.get(5, TimeUnit.SECONDS);
            assertEquals(List.of(1L), result.pendingUsers());
            assertEquals(RunOutcome.Window.PARTIAL, result.window());
        }
    }

    @Test
    void freezesHttpCountsBeforeLateWriteAndFinalizationWithTwoUsers() throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var control = new RunControl(UUID.randomUUID(), 2, clock.clock, clock, 0, 10);
            var outcome = new CompletableFuture<RunOutcome>();
            control.attach(outcome::complete);
            assertTrue(control.openWindow());

            var completed = new VuResult(VuResult.Status.COMPLETED, null, List.of(), List.of(), null);
            var users = launchCompletedUsers(control, completed);
            var first = users.getFirst();
            var second = users.getLast();
            assertTrue(first.user().join(Duration.ofSeconds(5)));
            assertTrue(second.user().join(Duration.ofSeconds(5)));

            var firstCall = control.actionObserver().start("http", "create");
            var secondCall = control.actionObserver().start("http", "create");
            firstCall.attempt();
            firstCall.finish(Status.SUCCESS, null, 5);
            control.confirmExit(first.id(), first.user(), completed);

            control.stop();
            clock.advance(15);
            secondCall.attempt();
            while (clock.runNextReady()) {
                // Deliver the stop deadlines after the late write.
            }
            var snapshot = outcome.get(5, TimeUnit.SECONDS);
            var row = snapshot.httpMetrics().actions().get("create");

            assertEquals(RunOutcome.Window.PARTIAL, snapshot.window());
            assertEquals(List.of(second.id()), snapshot.pendingUsers());
            assertEquals(2, row.started());
            assertEquals(1, row.attempts());
            assertEquals(1, row.completed());
            assertEquals(1, row.unfinished());
            assertEquals(Optional.of(Duration.ofNanos(10)), snapshot.httpMetrics().windowDuration());
            assertThrows(UnsupportedOperationException.class, () -> snapshot.httpMetrics().actions().clear());

            secondCall.finish(Status.CANCELLED, "RUN_STOP", 10);
            control.confirmExit(second.id(), second.user(), completed);
            control.finish();
            assertSame(snapshot, outcome.get(5, TimeUnit.SECONDS));
            assertSame(row, snapshot.httpMetrics().actions().get("create"));
            assertEquals(0, row.cancelled());
        }
    }

    private static void awaitReleaseIgnoringInterrupts(CountDownLatch release, CountDownLatch interrupted) {
        while (true) {
            try {
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return;
            } catch (InterruptedException exception) {
                interrupted.countDown();
            }
        }
    }

    private static List<VuAdmission.Result> launchCompletedUsers(RunControl control, VuResult completed) {
        var first = control.slots().launch("orders", user -> new VirtualUser<>(user, () -> completed));
        var second = control.slots().launch("orders", user -> new VirtualUser<>(user, () -> completed));
        return List.of(first, second);
    }

    private static RunSettings settings() {
        return new RunSettings("orders", 1, 1, IterationPolicy.ONCE, null, Duration.ZERO, Duration.ofNanos(10));
    }
}
