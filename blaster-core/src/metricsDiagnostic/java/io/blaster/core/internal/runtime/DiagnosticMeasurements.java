package io.blaster.core.internal.runtime;

/** Optional observations used by the local metrics diagnostic harness. */
public interface DiagnosticMeasurements {
    boolean beforeIteration(long userId, long windowStart) throws InterruptedException;

    void action(long durationNanos);

    void admission(long durationNanos);

    void freeze(long durationNanos, long endEpochMillis);
}
