package io.blaster.api;

import java.util.Objects;

public record Failure(String reason, Phase phase, Throwable cause, Failure originalFailure) {
    public enum Phase {
        BODY, BUILD_ITERATION, BUILD_NEXT_ACTION, ON_FAILURE, SETUP, START_VU, TEARDOWN, RESOURCE_CLOSE
    }

    public Failure {
        if (Objects.requireNonNull(reason, "reason").isBlank()) {
            throw new IllegalArgumentException("Failure reason must not be blank");
        }
        Objects.requireNonNull(phase, "phase");
    }

    public Failure(String reason, Phase phase, Throwable cause) {
        this(reason, phase, cause, null);
    }
}
