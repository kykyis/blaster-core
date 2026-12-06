package io.blaster.core;

import java.time.Duration;
import java.util.Objects;

public record RunSettings(String scenarioId, int users, int maxActiveUsers, IterationPolicy iterations,
                          Duration vuTimeout, Duration stopGracePeriod, Duration stopInterruptWait) {
    private static final Duration DEFAULT_STOP_WAIT = Duration.ofSeconds(5);

    public RunSettings {
        Objects.requireNonNull(scenarioId, "scenarioId");
        Objects.requireNonNull(iterations, "iterations");
        if (vuTimeout != null && NanoClock.toNanos(vuTimeout) == 0) {
            throw new IllegalArgumentException("Virtual user timeout must be positive");
        }
        NanoClock.toNanos(stopGracePeriod);
        NanoClock.toNanos(stopInterruptWait);
        NanoClock.toNanos(stopGracePeriod.plus(stopInterruptWait));
        if (users < 1 || users > maxActiveUsers) {
            throw new IllegalArgumentException("Expected 1 <= users <= maxActiveUsers");
        }
    }

    public RunSettings(String scenarioId, int users, int maxActiveUsers, IterationPolicy iterations, Duration vuTimeout) {
        this(scenarioId, users, maxActiveUsers, iterations, vuTimeout, DEFAULT_STOP_WAIT, DEFAULT_STOP_WAIT);
    }

    public RunSettings(String scenarioId, int users, int maxActiveUsers, IterationPolicy iterations) {
        this(scenarioId, users, maxActiveUsers, iterations, null);
    }

    public RunSettings(String scenarioId, int users) {
        this(scenarioId, users, users, IterationPolicy.ONCE);
    }
}
