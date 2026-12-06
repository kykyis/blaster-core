package io.blaster.core;

import java.util.List;

import io.blaster.api.Failure;

public record VuResult(Status status, Failure failure, List<IterationResult> iterations) {
    public enum Status {
        COMPLETED, FAILED, CANCELLED
    }

    public VuResult {
        iterations = List.copyOf(iterations);
    }

    static VuResult of(IterationResult iteration) {
        Status status = iteration.status() == IterationResult.Status.CANCELLED
                ? Status.CANCELLED : iteration.buildFailed() ? Status.FAILED : Status.COMPLETED;
        return new VuResult(status, status == Status.COMPLETED ? null : iteration.failure(), List.of(iteration));
    }
}
