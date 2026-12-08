package io.blaster.core.run.result;

import java.util.List;

import io.blaster.api.failure.Failure;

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
}
