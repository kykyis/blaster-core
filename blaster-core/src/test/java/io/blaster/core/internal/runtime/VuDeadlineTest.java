package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.ArrayList;
import java.util.UUID;

import io.blaster.api.context.UserContext;
import io.blaster.api.failure.ActionFailureException;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.ActionObserver;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.run.result.ActionResult;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class VuDeadlineTest {
    @Test
    void checksTheAbsoluteDeadlineBeforeHandlingAConcurrentOperationTimeout() {
        try (var timer = new ManualDeadlineTimer()) {
            var control = new VuControl(new Object(), timer.clock, 0, Duration.ofNanos(10));
            var user = new UserContext(UUID.randomUUID(), "orders", 1, resource -> fail(), control::remainingBudget);
            var results = new ArrayList<ActionResult<?>>();
            var actions = new ActionExecutor(timer.clock, control.lock(), control::currentCancellation, results::add,
                    ActionObserver.NONE);
            control.arm(Thread.currentThread(), timer);
            var step = action("exchange", context -> {
                assertEquals(Duration.ofNanos(10), context.remainingBudget().orElseThrow());
                timer.advance(10);
                throw new ActionFailureException("TIMEOUT", "Exchange failed");
            }).onFailure((failure, draft) -> fail("Handler must not run"));

            assertEquals("VU_DEADLINE", actions.execute(step, user).failure().reason());
            assertEquals(Duration.ZERO, user.remainingBudget().orElseThrow());
            assertEquals(1, results.size());
            control.enterCleanup();
            assertFalse(timer.runNextReady());
        }
    }

    @Test
    void preservesAnEarlierCancellationAndRemovesTheTimerOnNormalExit() {
        try (var timer = new ManualDeadlineTimer()) {
            var cancelled = new VuControl(new Object(), timer.clock, 0, Duration.ofNanos(10));
            cancelled.cancel("RUN_STOP");
            timer.advance(10);
            assertEquals("RUN_STOP", cancelled.enterCleanup());

            var finished = new VuControl(new Object(), timer.clock, 10, Duration.ofNanos(10));
            finished.arm(Thread.currentThread(), timer);
            assertNull(finished.enterCleanup());
            timer.advance(10);
            assertFalse(timer.runNextReady());
        }
    }
}
