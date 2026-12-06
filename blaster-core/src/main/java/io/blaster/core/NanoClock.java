package io.blaster.core;

import java.time.Duration;
import java.util.Objects;
import java.util.function.LongSupplier;

record NanoClock(LongSupplier source) {
    NanoClock {
        Objects.requireNonNull(source, "source");
    }

    static NanoClock system() {
        return new NanoClock(System::nanoTime);
    }

    long now() {
        return source.getAsLong();
    }

    // Subtraction handles wraparound for intervals shorter than 2^63 nanoseconds.
    static long elapsed(long start, long end) {
        return end - start;
    }

    static long toNanos(Duration interval) {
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
