package io.blaster.core;

import io.blaster.api.ActionOutcome;

public record ActionResult<T>(String name, ActionOutcome<T> outcome, long durationNanos, boolean cancelled,
                              String scenarioId) {
    ActionResult(String name, ActionOutcome<T> outcome, long durationNanos, boolean cancelled) {
        this(name, outcome, durationNanos, cancelled, null);
    }

    ActionResult<T> inScenario(String scenarioId) {
        return new ActionResult<>(name, outcome, durationNanos, cancelled, scenarioId);
    }
    ActionResult<T> summary() {
        var failure = outcome.failure();
        ActionOutcome<T> reduced = failure == null ? ActionOutcome.successWithoutValue()
                : ActionOutcome.failed(HistorySettings.summarize(failure));
        return new ActionResult<>(name, reduced, durationNanos, cancelled, scenarioId);
    }
}
