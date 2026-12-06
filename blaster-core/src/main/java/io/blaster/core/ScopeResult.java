package io.blaster.core;

import io.blaster.api.Failure;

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
