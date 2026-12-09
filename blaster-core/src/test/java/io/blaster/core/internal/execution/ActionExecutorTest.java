package io.blaster.core.internal.execution;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import io.blaster.api.context.UserContext;
import io.blaster.api.failure.ActionFailureException;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.result.ActionResult;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static io.blaster.api.failure.Failure.Phase.BODY;
import static org.junit.jupiter.api.Assertions.*;

class ActionExecutorTest {
    private final List<ActionResult<?>> results = new ArrayList<>();
    private final UserContext user = new UserContext(UUID.randomUUID(), "scenario", 1);
    private String cancellation;
    private final ActionExecutor executor = new ActionExecutor(new NanoClock(() -> 0), () -> cancellation,
            results::add);

    @Test
    void runsOnTheCallingThreadAndRecordsPresentNull() {
        var caller = Thread.currentThread();
        var outcome = executor.execute(action("empty", context -> {
            assertSame(caller, Thread.currentThread());
            assertSame(user, context);
            return null;
        }), user);
        assertTrue(outcome.hasValue());
        assertNull(outcome.value());
        assertEquals(1, results.size());
        assertSame(outcome, results.getFirst().outcome());
    }

    @Test
    void keepsExpectedFailureReasonAndExceptionDiagnostics() {
        var cause = new ActionFailureException("REJECTED", "Order rejected");
        verifyFailure("REJECTED", cause);
    }

    @Test
    void reportsCheckedExceptionsAndAssertionErrors() {
        verifyFailure("IOException", new IOException());
        results.clear();
        verifyFailure("AssertionError", new AssertionError());
    }

    @Test
    void restoresInterruptAndUsesTheRegisteredCauseWhenPresent() {
        try {
            verifyFailure("INTERRUPTED", new InterruptedException());
            assertTrue(Thread.interrupted());
            results.clear();

            var interrupted = new InterruptedException();
            var interruptedAction = action("fail", context -> {
                cancellation = "RUN_STOP";
                throw interrupted;
            });
            assertEquals("RUN_STOP", executor.execute(interruptedAction, user).failure().reason());
            assertSame(interrupted, results.getFirst().outcome().failure().cause());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void recordsFatalErrorsOnceAndRethrowsTheOriginal() {
        var error = new LinkageError("broken");
        assertSame(error, assertThrows(LinkageError.class,
                () -> executor.execute(action("fatal", context -> {
                    throw error;
                }), user)));
        assertEquals(1, results.size());
        assertSame(error, results.getFirst().outcome().failure().cause());
    }

    private void verifyFailure(String reason, Throwable cause) {
        var outcome = executor.execute(action("fail", context -> {
            if (cause instanceof Exception exception) {
                throw exception;
            }
            throw (AssertionError) cause;
        }), user);
        assertEquals(1, results.size());
        assertSame(outcome, results.getFirst().outcome());
        assertEquals(reason, outcome.failure().reason());
        assertEquals(BODY, outcome.failure().phase());
        assertSame(cause, outcome.failure().cause());
    }
}
