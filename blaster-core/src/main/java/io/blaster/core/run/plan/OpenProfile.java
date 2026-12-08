package io.blaster.core.run.plan;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.Objects;

import io.blaster.core.internal.time.NanoClock;

/** An absolute arrival schedule for one new virtual user per slot. */
public final class OpenProfile {
    private static final BigDecimal HALF = new BigDecimal("0.5");

    private final BigDecimal rate;
    private final BigDecimal unit;
    private final Duration duration;
    private final long total;

    public OpenProfile(BigDecimal usersPerSecond, Duration duration) {
        this(usersPerSecond, Duration.ofSeconds(1), duration);
    }

    /** The rate counts starts per unit of time, such as a second or an hour. */
    public OpenProfile(BigDecimal usersPerUnit, Duration unit, Duration duration) {
        this.rate = Objects.requireNonNull(usersPerUnit, "usersPerUnit");
        long unitNanos = NanoClock.toNanos(unit);
        long end = NanoClock.toNanos(duration);
        if (rate.signum() < 0 || unitNanos == 0 || end == 0) {
            throw new IllegalArgumentException("Expected a non-negative rate and positive durations");
        }
        this.unit = BigDecimal.valueOf(unitNanos);
        this.duration = duration;
        try {
            total = rate.multiply(BigDecimal.valueOf(end)).subtract(this.unit.multiply(HALF))
                    .divide(this.unit, 0, RoundingMode.CEILING).longValueExact();
        } catch (ArithmeticException tooMany) {
            throw new IllegalArgumentException("Open slot count exceeds the supported range", tooMany);
        }
    }

    public Duration duration() {
        return duration;
    }

    public long total() {
        return total;
    }

    /** Number of plan offsets at or before this elapsed time, excluding the profile end. */
    public long dueBy(long elapsedNanos) {
        if (elapsedNanos < 0) {
            return 0;
        }
        if (elapsedNanos >= duration.toNanos() - 1) {
            return total;
        }
        return rate.multiply(BigDecimal.valueOf(elapsedNanos)).add(unit.multiply(HALF))
                .divide(unit, 0, RoundingMode.FLOOR).longValueExact();
    }

    /** Offset of a zero-based slot, rounded up to a representable nanosecond within the window. */
    public long offsetOf(long slot) {
        Objects.checkIndex(slot, total);
        return Math.min(duration.toNanos() - 1, BigDecimal.valueOf(slot).add(HALF).multiply(unit)
                .divide(rate, 0, RoundingMode.CEILING).longValueExact());
    }
}
