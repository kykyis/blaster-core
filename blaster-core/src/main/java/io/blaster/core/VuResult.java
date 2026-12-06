package io.blaster.core;

import java.util.List;

import io.blaster.api.Failure;

public record VuResult(Status status, Failure failure, List<IterationResult> iterations,
                       List<Failure> cleanupFailures) {
    public enum Status {
        COMPLETED, FAILED, CANCELLED
    }

    public VuResult {
        iterations = List.copyOf(iterations);
        cleanupFailures = List.copyOf(cleanupFailures);
    }

    VuResult(Status status, Failure failure, List<IterationResult> iterations) {
        this(status, failure, iterations, List.of());
    }

    static VuResult of(IterationResult iteration) {
        Status status = iteration.status() == IterationResult.Status.CANCELLED
                ? Status.CANCELLED : iteration.buildFailed() ? Status.FAILED : Status.COMPLETED;
        return new VuResult(status, status == Status.COMPLETED ? null : iteration.failure(), List.of(iteration));
    }

    VuResult afterCleanup(CleanupFailures cleanup) {
        Status finalStatus = status == Status.COMPLETED && !cleanup.all().isEmpty() ? Status.FAILED : status;
        return new VuResult(finalStatus, cleanup.primary(failure), iterations, cleanup.all());
    }
}
