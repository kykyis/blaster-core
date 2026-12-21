package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.blaster.api.context.UserContext;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.ActionObserver;
import io.blaster.core.internal.execution.IterationExecutor;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.run.RunFixtures;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.result.VuResult;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static io.blaster.api.failure.Failure.Phase.TEARDOWN;
import static org.junit.jupiter.api.Assertions.*;

class VuCleanupCancellationTest {
    @Test
    void waitsForReservedInterruptAndRunsTeardownWithClearFlag() throws Exception {
        var clock = NanoClock.system();
        var user = new UserContext(UUID.randomUUID(), "orders", 1);
        var run = new RunControl(user.runId(), 1);
        var state = new VuControl(run);

        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var teardown = new CountDownLatch(1);
        var interruptedAtExit = new AtomicBoolean();
        var hooks = new Lifecycle<UserContext, VuResult>(context -> {
        }, (context, result) -> verifyTeardown(result, teardown));

        var executor = new IterationExecutor(
                new ActionExecutor(clock, state.lock(), state::currentCancellation, result -> {
                }, ActionObserver.NONE));

        var work = new VuWork(executor, context -> action("wait", active -> {
            started.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return null;
        }), user, hooks, IterationPolicy.ONCE, clock, 0, run, state);
        var vu = observeInterrupt(user, work, interruptedAtExit);

        try (var timer = new ManualDeadlineTimer()) {
            state.arm(vu.thread(), timer);
            vu.start();
            RunFixtures.await(started);
            var delayedSignal = state.reserveSignal("RUN_STOP");
            assertNotNull(delayedSignal);

            try {
                release.countDown();
                assertFalse(vu.join(Duration.ofMillis(20)));
                assertEquals(1, teardown.getCount());
            } finally {
                delayedSignal.deliver();
            }

            var result = vu.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals("RUN_STOP", result.failure().reason());
            assertEquals(List.of(TEARDOWN), result.cleanupFailures().stream().map(failure -> failure.phase()).toList());
            assertEquals(0, teardown.getCount());
            assertTrue(interruptedAtExit.get());
        }
    }

    private static void verifyTeardown(VuResult result, CountDownLatch teardown) throws InterruptedException {
        assertFalse(Thread.currentThread().isInterrupted());
        assertEquals(VuResult.Status.CANCELLED, result.status());
        assertTrue(new CountDownLatch(0).await(1, TimeUnit.SECONDS));
        teardown.countDown();
        throw new InterruptedException("teardown failure");
    }

    private static VirtualUser<VuResult> observeInterrupt(UserContext user, VuWork work,
            AtomicBoolean interruptedAtExit) {
        return new VirtualUser<>(user, () -> {
            var result = work.run();
            interruptedAtExit.set(Thread.currentThread().isInterrupted());
            return result;
        });
    }
}
