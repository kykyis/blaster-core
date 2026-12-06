package io.blaster.core;

import io.blaster.api.Failure;

public record IterationResult(Status status, Failure failure, boolean buildFailed, long number) {
    public enum Status {
        SUCCESS, FAILED, CANCELLED
    }

    IterationResult(Failure failure) {
        this(failure == null ? Status.SUCCESS : Status.FAILED, failure, false, 0);
    }

    static IterationResult buildFailure(Failure failure) {
        return new IterationResult(Status.FAILED, failure, true, 0);
    }

    static IterationResult cancelled(Failure failure) {
        return new IterationResult(Status.CANCELLED, failure, false, 0);
    }

    IterationResult numbered(long number) {
        return new IterationResult(status, failure, buildFailed, number);
    }

    IterationResult summary() {
        return failure == null ? this : new IterationResult(status, HistorySettings.summarize(failure), buildFailed, number);
    }

    public boolean succeeded() {
        return status == Status.SUCCESS;
    }
}
