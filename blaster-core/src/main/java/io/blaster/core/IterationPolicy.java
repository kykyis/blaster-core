package io.blaster.core;

import io.blaster.core.internal.time.NanoClock;

import java.time.Duration;

public record IterationPolicy(long maxIterations, Duration window) {
    public static final IterationPolicy ONCE = new IterationPolicy(1, null);

    public IterationPolicy {
        if (maxIterations < 0) {
            throw new IllegalArgumentException("Iteration limit must be non-negative");
        }
        if (window != null) {
            NanoClock.toNanos(window);
        }
    }

    boolean admits(long started, NanoClock clock, long windowStart) {
        return started < maxIterations
                && (window == null || NanoClock.elapsed(windowStart, clock.now()) < window.toNanos());
    }
}
