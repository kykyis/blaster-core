package io.blaster.core.internal.time;

import java.time.Duration;
import java.util.Objects;
import java.util.function.LongSupplier;

public record NanoClock(LongSupplier source) {
    public NanoClock {
        Objects.requireNonNull(source, "source");
    }

    public static NanoClock system() {
        return new NanoClock(System::nanoTime);
    }

    public long now() {
        return source.getAsLong();
    }

    // Subtraction handles wraparound for intervals shorter than 2^63 nanoseconds.
    public static long elapsed(long start, long end) {
        return end - start;
    }

    public static long toNanos(Duration interval) {
        Objects.requireNonNull(interval, "interval");
        if (interval.isNegative()) {
            throw new IllegalArgumentException("Interval must be non-negative: " + interval);
        }
        try {
            return interval.toNanos();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Interval exceeds the nanosecond range: " + interval, exception);
        }
    }
}
