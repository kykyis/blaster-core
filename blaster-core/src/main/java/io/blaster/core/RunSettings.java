package io.blaster.core;

import java.util.Objects;

public record RunSettings(String scenarioId, int users, int maxActiveUsers, IterationPolicy iterations) {
    public RunSettings {
        Objects.requireNonNull(scenarioId, "scenarioId");
        Objects.requireNonNull(iterations, "iterations");
        if (users < 1 || users > maxActiveUsers) {
            throw new IllegalArgumentException("Expected 1 <= users <= maxActiveUsers");
        }
    }

    public RunSettings(String scenarioId, int users) {
        this(scenarioId, users, users, IterationPolicy.ONCE);
    }
}
