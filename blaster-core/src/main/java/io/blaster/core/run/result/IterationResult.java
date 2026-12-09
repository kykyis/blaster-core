package io.blaster.core.run.result;

import io.blaster.api.failure.Failure;

public record IterationResult(Status status, Failure failure, boolean buildFailed, long number) {
    public enum Status {
        SUCCESS, FAILED, CANCELLED
    }

    public IterationResult numbered(long number) {
        return new IterationResult(status, failure, buildFailed, number);
    }

    public IterationResult summary() {
        return failure == null
                ? this
                : new IterationResult(status, ActionResult.summarize(failure), buildFailed, number);
    }

    public boolean succeeded() {
        return status == Status.SUCCESS;
    }
}
