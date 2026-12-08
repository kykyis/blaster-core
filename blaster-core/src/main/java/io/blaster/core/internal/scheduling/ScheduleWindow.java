package io.blaster.core.internal.scheduling;

import java.time.Duration;

import io.blaster.core.internal.time.NanoClock;

/**
 * An admission interval measured from a run's monotonic clock origin.
 * A closed target counts concurrent users, an open slot schedules a user start,
 * an iteration executes a scenario, and an HTTP attempt sends a request.
 */
public record ScheduleWindow(long start, long durationNanos) {
    public ScheduleWindow(long start, Duration duration) {
        this(start, NanoClock.toNanos(duration));
    }

    public ScheduleWindow {
        if (durationNanos < 0) {
            throw new IllegalArgumentException("Schedule duration must be non-negative");
        }
    }

    public boolean contains(long now) {
        long offset = NanoClock.elapsed(start, now);
        return offset >= 0 && offset < durationNanos;
    }
}
