package io.blaster.core;

import java.util.List;

import io.blaster.api.Failure;

public record VuResult(Status status, Failure failure, List<IterationResult> iterations,
                       List<Failure> cleanupFailures, String detail, ResultCounts iterationCounts) {
    public enum Status {
        COMPLETED, FAILED, CANCELLED
    }

    public VuResult {
        iterations = List.copyOf(iterations);
        cleanupFailures = List.copyOf(cleanupFailures);
    }

    public VuResult(Status status, Failure failure, List<IterationResult> iterations,
                    List<Failure> cleanupFailures, String detail) {
        this(status, failure, iterations, cleanupFailures, detail, ResultCounts.ofIterations(iterations));
    }

    VuResult(Status status, Failure failure, List<IterationResult> iterations) {
        this(status, failure, iterations, List.of(), null);
    }

    VuResult afterCleanup(CleanupFailures cleanup) {
        Status finalStatus = status == Status.COMPLETED && !cleanup.all().isEmpty() ? Status.FAILED : status;
        return new VuResult(finalStatus, cleanup.primary(failure), iterations, cleanup.all(), detail, iterationCounts);
    }
}
