package io.blaster.core;

import java.time.Duration;
import java.util.Objects;

public record RunSettings(String scenarioId, int users, int maxActiveUsers, IterationPolicy iterations, Duration vuTimeout) {
    public RunSettings {
        Objects.requireNonNull(scenarioId, "scenarioId");
        Objects.requireNonNull(iterations, "iterations");
        if (vuTimeout != null && NanoClock.toNanos(vuTimeout) == 0) {
            throw new IllegalArgumentException("Virtual user timeout must be positive");
        }
        if (users < 1 || users > maxActiveUsers) {
            throw new IllegalArgumentException("Expected 1 <= users <= maxActiveUsers");
        }
    }

    public RunSettings(String scenarioId, int users, int maxActiveUsers, IterationPolicy iterations) {
        this(scenarioId, users, maxActiveUsers, iterations, null);
    }

    public RunSettings(String scenarioId, int users) {
        this(scenarioId, users, users, IterationPolicy.ONCE);
    }
}
