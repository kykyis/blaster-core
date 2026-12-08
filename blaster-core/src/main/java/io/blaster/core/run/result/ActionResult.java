package io.blaster.core.run.result;

import io.blaster.api.action.ActionOutcome;
import io.blaster.api.failure.Failure;

public record ActionResult<T>(String name, ActionOutcome<T> outcome, long durationNanos, boolean cancelled,
                              String scenarioId) {
    public ActionResult<T> inScenario(String scenarioId) {
        return new ActionResult<>(name, outcome, durationNanos, cancelled, scenarioId);
    }
    public ActionResult<T> summary() {
        var failure = outcome.failure();
        ActionOutcome<T> reduced = failure == null ? ActionOutcome.successWithoutValue()
                : ActionOutcome.failed(ActionResult.summarize(failure));
        return new ActionResult<>(name, reduced, durationNanos, cancelled, scenarioId);
    }

    static Failure summarize(Failure failure) {
        var check = failure.check();
        var summary = new Failure(failure.reason(), failure.phase(), null);
        return check == null ? summary : summary.withCheck(new Failure.CheckDiagnostic(check.name(), null));
    }
}
