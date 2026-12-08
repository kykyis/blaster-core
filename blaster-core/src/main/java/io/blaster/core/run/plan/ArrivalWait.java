package io.blaster.core.run.plan;

import java.time.Duration;

import io.blaster.core.internal.time.NanoClock;

/** Bounds the number and age of open arrivals waiting for an available VU slot. */
public record ArrivalWait(int maxDepth, Duration maxAge) {
    public ArrivalWait {
        if (maxDepth < 1 || NanoClock.toNanos(maxAge) == 0) {
            throw new IllegalArgumentException("Arrival wait bounds must be positive");
        }
    }
}
