package io.blaster.core.lifecycle;

import io.blaster.api.failure.Failure;

public record ScopeResult(Status status, Failure failure) {
    public enum Status {
        COMPLETED, FAILED, STOPPED, ABORTED
    }

    public ScopeResult(Failure failure) {
        this(failure == null ? Status.COMPLETED : Status.FAILED, failure);
    }

    public boolean succeeded() {
        return status == Status.COMPLETED;
    }
}
