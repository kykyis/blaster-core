package io.blaster.core.run.plan;

import io.blaster.core.internal.time.NanoClock;

import java.time.Duration;
import java.util.Objects;

public record RunSettings(String scenarioId, int users, int maxActiveUsers, IterationPolicy iterations,
                          Duration vuTimeout, Duration stopGracePeriod, Duration stopInterruptWait,
                          HistorySettings history, boolean scheduledClosed) {
    private static final Duration DEFAULT_STOP_WAIT = Duration.ofSeconds(5);

    public RunSettings {
        Objects.requireNonNull(scenarioId, "scenarioId");
        Objects.requireNonNull(iterations, "iterations");
        Objects.requireNonNull(history, "history");
        if (scheduledClosed && (iterations.window() == null || iterations.window().isZero())) {
            throw new IllegalArgumentException("Expected a positive closed scheduling window");
        }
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

    public RunSettings(String scenarioId, int users, int maxActiveUsers, IterationPolicy iterations,
                       Duration vuTimeout, Duration stopGracePeriod, Duration stopInterruptWait, HistorySettings history) {
        this(scenarioId, users, maxActiveUsers, iterations, vuTimeout, stopGracePeriod, stopInterruptWait, history, false);
    }

    /** Runs a constant closed target within a half-open admission window. */
    public static RunSettings constantClosed(String scenarioId, int users, int maxActiveUsers, Duration window) {
        return new RunSettings(scenarioId, users, maxActiveUsers, new IterationPolicy(Long.MAX_VALUE, window), null,
                DEFAULT_STOP_WAIT, DEFAULT_STOP_WAIT, HistorySettings.DEFAULT, true);
    }

    public RunSettings(String scenarioId, int users, int maxActiveUsers, IterationPolicy iterations,
                       Duration vuTimeout, Duration stopGracePeriod, Duration stopInterruptWait) {
        this(scenarioId, users, maxActiveUsers, iterations, vuTimeout, stopGracePeriod, stopInterruptWait,
                HistorySettings.DEFAULT);
    }

    public RunSettings withHistory(HistorySettings settings) {
        return new RunSettings(scenarioId, users, maxActiveUsers, iterations, vuTimeout, stopGracePeriod,
                stopInterruptWait, settings);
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
