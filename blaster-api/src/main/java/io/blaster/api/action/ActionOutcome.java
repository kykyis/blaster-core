package io.blaster.api.action;

import java.util.Objects;

import io.blaster.api.failure.Failure;

public record ActionOutcome<T>(Status status, boolean hasValue, T value, Failure failure) {
    public enum Status {
        SUCCESS, FAILED
    }

    public ActionOutcome {
        Objects.requireNonNull(status, "status");
        if (status == Status.SUCCESS && failure != null
                || status == Status.FAILED && (failure == null || hasValue)
                || !hasValue && value != null) {
            throw new IllegalArgumentException("Inconsistent action outcome");
        }
    }

    public static <T> ActionOutcome<T> success(T value) {
        return new ActionOutcome<>(Status.SUCCESS, true, value, null);
    }

    public static <T> ActionOutcome<T> successWithoutValue() {
        return new ActionOutcome<>(Status.SUCCESS, false, null, null);
    }

    public static <T> ActionOutcome<T> failed(Failure failure) {
        return new ActionOutcome<>(Status.FAILED, false, null, failure);
    }
}
