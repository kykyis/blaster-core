package io.blaster.core;

import io.blaster.api.Failure;

public record IterationResult(Status status, Failure failure, boolean buildFailed, long number) {
    public enum Status {
        SUCCESS, FAILED, CANCELLED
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
