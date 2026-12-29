package io.blaster.core.internal.execution;

import io.blaster.core.run.result.ActionResult;

/** Receives measurement events at the executor's admission and finalization boundaries. */
@FunctionalInterface
public interface ActionObserver {
    ActionObserver NONE = (kind, name) -> Measurement.NONE;

    Measurement start(String kind, String name);

    @FunctionalInterface
    interface Measurement {
        Measurement NONE = (status, reason, durationNanos) -> true;

        default boolean finish(ActionResult<?> result) {
            var failure = result.outcome().failure();
            var status = result.cancelled() ? Status.CANCELLED : failure == null ? Status.SUCCESS : Status.ERROR;
            return finish(status, failure == null ? null : failure.reason(), result.durationNanos());
        }

        /** Return whether this finalization belongs to the current snapshot. */
        boolean finish(Status status, String reason, long durationNanos);

        default void attempt() {
        }
    }

    enum Status {
        SUCCESS, ERROR, CANCELLED
    }
}
