package io.blaster.core.internal.execution;

/** Receives measurement events at the executor's admission and finalization boundaries. */
@FunctionalInterface
public interface ActionObserver {
    ActionObserver NONE = (kind, name) -> Measurement.NONE;

    Measurement start(String kind, String name);

    @FunctionalInterface
    interface Measurement {
        Measurement NONE = (status, reason, durationNanos) -> {
        };

        void finish(Status status, String reason, long durationNanos);

        default void attempt() {
        }
    }

    enum Status {
        SUCCESS, ERROR, CANCELLED
    }
}
