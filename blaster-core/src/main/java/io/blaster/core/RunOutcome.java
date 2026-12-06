package io.blaster.core;

import java.util.List;
import java.util.UUID;

import io.blaster.api.Failure;

public record RunOutcome(UUID runId, Status status, Window window, Failure failure, List<Failure> cleanupFailures) {
    public enum Status {
        COMPLETED, FAILED
    }

    public enum Window {
        NOT_STARTED, COMPLETE
    }

    public RunOutcome {
        cleanupFailures = List.copyOf(cleanupFailures);
    }
}
