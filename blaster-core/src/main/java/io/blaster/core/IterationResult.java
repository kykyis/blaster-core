package io.blaster.core;

import io.blaster.api.Failure;

record IterationResult(Failure failure) {
    boolean succeeded() {
        return failure == null;
    }
}
