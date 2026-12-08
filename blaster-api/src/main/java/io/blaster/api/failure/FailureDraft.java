package io.blaster.api.failure;

import io.blaster.api.action.ActionOutcome;

/** Proposed outcome for a single action invocation. */
public final class FailureDraft<T> {
    private ActionOutcome<T> outcome;

    public FailureDraft(Failure original) {
        outcome = ActionOutcome.failed(original);
    }

    public void recover(T value) {
        outcome = ActionOutcome.success(value);
    }

    public void recover() {
        outcome = ActionOutcome.successWithoutValue();
    }

    public void fail(Failure failure) {
        outcome = ActionOutcome.failed(failure);
    }

    public ActionOutcome<T> outcome() {
        return outcome;
    }
}
