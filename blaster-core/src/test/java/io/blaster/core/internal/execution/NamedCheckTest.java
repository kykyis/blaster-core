package io.blaster.core.internal.execution;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.blaster.api.check.Check;
import io.blaster.api.check.CheckResult;
import io.blaster.api.context.UserContext;
import io.blaster.core.internal.runtime.VuControl;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.result.ActionResult;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static io.blaster.api.failure.Failure.Phase.CHECK;
import static org.junit.jupiter.api.Assertions.*;

class NamedCheckTest {
    private final UserContext user = new UserContext(UUID.randomUUID(), "orders", 1);
    private final List<ActionResult<?>> records = new ArrayList<>();
    private final VuControl control = new VuControl(new Object());
    private final ActionExecutor actions = new ActionExecutor(NanoClock.system(), control.lock(),
            control::currentCancellation, records::add, ActionObserver.NONE);

    @Test
    void checksValuesInOrderAndStopsAtTheFirstFailure() {
        var calls = new ArrayList<Integer>();
        var detail = Map.of("minimum", 5, "actual", 4);
        var step = action("read", context -> 4)
                .check("positive", value -> {
                    calls.add(value);
                    return CheckResult.pass();
                })
                .check("minimum", value -> CheckResult.fail(detail))
                .check("unused", value -> fail());

        var failure = actions.execute(step, user).failure();
        assertEquals(List.of(4), calls);
        assertEquals("CHECK_FAILED", failure.reason());
        assertEquals(CHECK, failure.phase());
        assertEquals("minimum", failure.check().name());
        assertEquals(detail, failure.check().detail());
        assertEquals(1, records.size());
    }

    @Test
    void rejectsDuplicateAndBlankCheckNames() {
        var step = action("read", context -> 4).check("positive", value -> CheckResult.pass());

        assertThrows(IllegalArgumentException.class, () -> step.check("positive", value -> CheckResult.pass()));
        assertThrows(IllegalArgumentException.class, () -> step.check(" ", value -> CheckResult.pass()));
    }

    @Test
    void passesNullValuesToChecksAndKeepsSuccessfulValues() {
        var step = action("nullable", context -> null).check("pass", value -> {
            assertNull(value);
            return CheckResult.pass();
        });
        var result = actions.execute(step, user);
        assertTrue(result.hasValue());
        assertNull(result.value());
        assertNull(result.failure());
    }

    @Test
    void reportsNullResultsAndExceptionsWithTheCheckName() {
        verifyFailure("INVALID_CHECK_RESULT", value -> null, null);
        var checked = new IOException("Check failed");
        verifyFailure("IOException", value -> {
            throw checked;
        }, checked);
        var assertion = new AssertionError("Check failed");
        verifyFailure("AssertionError", value -> {
            throw assertion;
        }, assertion);
    }

    @Test
    void interruptionSkipsTheFailureHandlerAndKeepsTheCheckName() {
        var exception = new InterruptedException("Check interrupted");
        try {
            verifyFailure("INTERRUPTED", value -> {
                throw exception;
            }, exception);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void anExpectedFailureIsAvailableToTheFailureHandler() {
        var step = action("read", context -> 4).check("minimum", value -> CheckResult.fail(5))
                .onFailure((failure, draft) -> {
                    assertEquals("minimum", failure.check().name());
                    draft.recover(5);
                });
        assertEquals(5, actions.execute(step, user).value());
    }

    private void verifyFailure(String reason, Check<Integer> check, Throwable cause) {
        var step = action("read", context -> 4).check("value", check);
        if ("INTERRUPTED".equals(reason)) {
            step = step.onFailure((failure, draft) -> fail("Handler must not run"));
        }
        var failure = actions.execute(step, user).failure();
        assertEquals(reason, failure.reason());
        assertEquals(CHECK, failure.phase());
        assertEquals("value", failure.check().name());
        assertSame(cause, failure.cause());
    }
}
