package io.blaster.api.action;

import io.blaster.api.failure.Failure;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.ActionOutcome.Status.*;
import static io.blaster.api.failure.Failure.Phase.BODY;
import static org.junit.jupiter.api.Assertions.*;

class ActionOutcomeTest {
    @Test
    void distinguishesValuesIncludingNullFromAbsentValuesAndFailures() {
        assertEquals("value", ActionOutcome.success("value").value());
        assertTrue(ActionOutcome.success(null).hasValue());
        assertFalse(ActionOutcome.successWithoutValue().hasValue());

        var exception = new IllegalStateException("broken");
        var outcome = ActionOutcome.failed(new Failure("IllegalStateException", BODY, exception));
        assertEquals(FAILED, outcome.status());
        assertFalse(outcome.hasValue());
        assertSame(exception, outcome.failure().cause());
    }

    @Test
    void rejectsInconsistentOutcomes() {
        var failure = new Failure("BROKEN", BODY, null);
        assertThrows(IllegalArgumentException.class, () -> new ActionOutcome<>(SUCCESS, false, null, failure));
        assertThrows(IllegalArgumentException.class, () -> new ActionOutcome<>(SUCCESS, false, "hidden", null));
        assertThrows(IllegalArgumentException.class, () -> new ActionOutcome<>(FAILED, false, null, null));
        assertThrows(IllegalArgumentException.class, () -> new ActionOutcome<>(FAILED, true, null, failure));
    }
}
