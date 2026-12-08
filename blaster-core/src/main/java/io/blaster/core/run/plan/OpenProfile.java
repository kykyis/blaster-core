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
    private final BigDecimal endRate;
    private final BigDecimal unit;
    private final Duration duration;
    private final long total;

    public OpenProfile(BigDecimal usersPerSecond, Duration duration) {
        this(usersPerSecond, Duration.ofSeconds(1), duration);
    }

    /** The rate counts starts per unit of time, such as a second or an hour. */
    public OpenProfile(BigDecimal usersPerUnit, Duration unit, Duration duration) {
        this(usersPerUnit, usersPerUnit, unit, duration);
    }

    /** A linear change in the arrival rate, expressed in new users per second. */
    public static OpenProfile linear(BigDecimal from, BigDecimal to, Duration duration) {
        return new OpenProfile(from, to, Duration.ofSeconds(1), duration);
    }

    private OpenProfile(BigDecimal from, BigDecimal to, Duration unit, Duration duration) {
        this.rate = Objects.requireNonNull(from, "from");
        this.endRate = Objects.requireNonNull(to, "to");
        long unitNanos = NanoClock.toNanos(unit);
        long end = NanoClock.toNanos(duration);
        if (rate.signum() < 0 || endRate.signum() < 0 || unitNanos == 0 || end == 0) {
            throw new IllegalArgumentException("Expected a non-negative rate and positive durations");
        }
        this.unit = BigDecimal.valueOf(unitNanos);
        this.duration = duration;
        try {
            total = crossings(end, HALF.negate(), RoundingMode.CEILING);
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
        return crossings(elapsedNanos, HALF, RoundingMode.FLOOR);
    }

    /** Offset of a zero-based slot, rounded up to a representable nanosecond within the window. */
    public long offsetOf(long slot) {
        Objects.checkIndex(slot, total);
        long last = duration.toNanos() - 1;
        if (rate.compareTo(endRate) == 0) {
            return Math.min(last, BigDecimal.valueOf(slot).add(HALF).multiply(unit)
                    .divide(rate, 0, RoundingMode.CEILING).longValueExact());
        }
        long low = 0;
        while (low < last) {
            long mid = low + (last - low) / 2;
            if (dueBy(mid) <= slot) {
                low = mid + 1;
            } else {
                last = mid;
            }
        }
        return low;
    }

    private long crossings(long elapsedNanos, BigDecimal shift, RoundingMode rounding) {
        var time = BigDecimal.valueOf(elapsedNanos);
        var twiceSpan = BigDecimal.valueOf(duration.toNanos()).multiply(BigDecimal.TWO);
        var numerator = rate.multiply(twiceSpan).add(endRate.subtract(rate).multiply(time)).multiply(time);
        var denominator = unit.multiply(twiceSpan);
        return numerator.add(denominator.multiply(shift)).divide(denominator, 0, rounding).longValueExact();
    }
}
