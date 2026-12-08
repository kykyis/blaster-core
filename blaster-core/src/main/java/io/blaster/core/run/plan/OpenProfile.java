package io.blaster.core.run.plan;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

import io.blaster.core.internal.time.NanoClock;

/** An absolute arrival schedule for one new virtual user per slot. */
public final class OpenProfile implements ArrivalSlots {
    private static final BigDecimal HALF = new BigDecimal("0.5");

    private final BigDecimal twiceUnit;
    private final ProfileCurve curve;
    private final long total;
    private final long horizon;

    public OpenProfile(BigDecimal usersPerSecond, Duration duration) {
        this(usersPerSecond, Duration.ofSeconds(1), duration);
    }

    /** The rate counts starts per unit of time, such as a second or an hour. */
    public OpenProfile(BigDecimal usersPerUnit, Duration unit, Duration duration) {
        this(usersPerUnit, unit, List.of(new ProfilePart.Hold(duration)));
    }

    /** A linear change in the arrival rate, expressed in new users per second. */
    public static OpenProfile linear(BigDecimal from, BigDecimal to, Duration duration) {
        return new OpenProfile(from, List.of(new ProfilePart.Ramp(to, duration)));
    }

    public OpenProfile(BigDecimal usersPerSecond, List<ProfilePart> parts) {
        this(usersPerSecond, Duration.ofSeconds(1), parts);
    }

    /** Builds a segmented arrival curve in the supplied rate unit. */
    public OpenProfile(BigDecimal start, Duration unit, List<ProfilePart> parts) {
        long unitNanos = NanoClock.toNanos(unit);
        if (unitNanos == 0) {
            throw new IllegalArgumentException("Rate unit must be positive");
        }
        twiceUnit = BigDecimal.valueOf(unitNanos).multiply(BigDecimal.TWO);
        this.curve = ProfileCurve.compile(start, parts);
        horizon = curve.length();
        total = countTotal();
    }

    private OpenProfile(BigDecimal twiceUnit, ProfileCurve curve, long horizon) {
        this.twiceUnit = twiceUnit;
        this.curve = curve;
        this.horizon = horizon;
        total = countTotal();
    }

    private long countTotal() {
        long positionBeforeEnd = (horizon - 1) % curve.length();
        var last = curve.segmentAt(positionBeforeEnd);
        boolean flatEnd = last.from().signum() == 0 && last.to().signum() == 0;
        try {
            return crossingsAt(horizon, !flatEnd);
        } catch (ArithmeticException tooMany) {
            throw new IllegalArgumentException("Open slot count exceeds the supported range", tooMany);
        }
    }

    public OpenProfile repeat(long count) {
        return new OpenProfile(twiceUnit, curve, curve.repeatedLength(count));
    }

    public OpenProfile repeat(Duration duration) {
        return new OpenProfile(twiceUnit, curve, ProfileCurve.horizon(duration));
    }

    public Duration duration() {
        return Duration.ofNanos(horizon);
    }

    public long total() {
        return total;
    }

    /** Number of plan offsets at or before this elapsed time, excluding the profile end. */
    public long dueBy(long elapsedNanos) {
        if (elapsedNanos < 0) {
            return 0;
        }
        long end = horizon;
        if (elapsedNanos >= end - 1) {
            return total;
        }
        return crossingsAt(elapsedNanos, false);
    }

    private long crossingsAt(long elapsedNanos, boolean strict) {
        long cycles = elapsedNanos / curve.length();
        long position = elapsedNanos % curve.length();
        var segment = curve.segmentAt(position);
        var prefix = curve.area().multiply(BigDecimal.valueOf(cycles)).add(segment.prefix());
        var time = BigDecimal.valueOf(position - segment.start());
        var span = BigDecimal.valueOf(segment.end() - segment.start());
        var partial = segment.from().multiply(span).multiply(BigDecimal.TWO)
                .add(segment.to().subtract(segment.from()).multiply(time)).multiply(time);
        return roundedCrossings(prefix.multiply(span).add(partial), twiceUnit.multiply(span), strict);
    }

    /** Offset of a zero-based slot, rounded up to a representable nanosecond within the window. */
    public long offsetOf(long slot) {
        Objects.checkIndex(slot, total);
        long last = horizon - 1;
        if (curve.segments().size() == 1) {
            var segment = curve.segments().getFirst();
            if (segment.from().compareTo(segment.to()) == 0) {
                return Math.min(last, BigDecimal.valueOf(slot).add(HALF).multiply(twiceUnit)
                        .divide(segment.from().multiply(BigDecimal.TWO), 0, RoundingMode.CEILING).longValueExact());
            }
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

    private static long roundedCrossings(BigDecimal numerator, BigDecimal denominator, boolean strict) {
        var half = denominator.multiply(HALF);
        var adjusted = strict ? numerator.subtract(half) : numerator.add(half);
        return adjusted.divide(denominator, 0, strict ? RoundingMode.CEILING : RoundingMode.FLOOR).longValueExact();
    }
}
