package io.blaster.core;

import io.blaster.api.Failure;

public record IterationResult(Status status, Failure failure, boolean buildFailed) {
    public enum Status {
        SUCCESS, FAILED, CANCELLED
    }

    IterationResult(Failure failure) {
        this(failure == null ? Status.SUCCESS : Status.FAILED, failure, false);
    }

    static IterationResult buildFailure(Failure failure) {
        return new IterationResult(Status.FAILED, failure, true);
    }

    static IterationResult cancelled(Failure failure) {
        return new IterationResult(Status.CANCELLED, failure, false);
    }

    public boolean succeeded() {
        return status == Status.SUCCESS;
    }
}
