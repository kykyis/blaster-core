package io.blaster.core;

import io.blaster.api.Failure;

public record ScopeResult(Failure failure) {
    public boolean succeeded() {
        return failure == null;
    }
}
