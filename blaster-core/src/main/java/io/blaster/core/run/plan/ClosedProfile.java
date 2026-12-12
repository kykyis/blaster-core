package io.blaster.core.run.plan;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/** A closed target over a half-open interval, expressed in concurrent users. */
public final class ClosedProfile {
    private final int startVus;
    private final int endVus;
    private final int peakUsers;
    private final ProfileCurve curve;
    private final long horizon;

    public ClosedProfile(int startVus, int endVus, Duration duration) {
        this(startVus, List.of(new ProfilePart.Ramp(endVus, duration)));
    }

    public ClosedProfile(int startVus, List<ProfilePart> parts) {
        this(startVus, ProfileCurve.compile(BigDecimal.valueOf(startVus), parts), 0);
    }

    private ClosedProfile(int startVus, ProfileCurve curve, long horizon) {
        this.startVus = startVus;
        this.curve = curve;
        this.horizon = horizon == 0 ? curve.length() : horizon;
        int peak = startVus;
        try {
            for (var segment : curve.segments()) {
                peak = Math.max(peak, Math.max(segment.from().intValueExact(), segment.to().intValueExact()));
            }
            endVus = curve.segments().getLast().to().intValueExact();
        } catch (ArithmeticException invalid) {
            throw new IllegalArgumentException("Closed targets must be whole user counts in the supported range",
                    invalid);
        }
        peakUsers = peak;
    }

    /** Holds a baseline, steps to a peak, and returns to the baseline. */
    public static ClosedProfile spike(int baseline, int peak, Duration before, Duration during, Duration after) {
        if (peak < baseline) {
            throw new IllegalArgumentException("Spike peak must reach the baseline");
        }
        return new ClosedProfile(baseline, List.of(new ProfilePart.Hold(before), new ProfilePart.Step(peak),
                new ProfilePart.Hold(during), new ProfilePart.Step(baseline), new ProfilePart.Hold(after)));
    }

    public ClosedProfile repeat(long count) {
        return new ClosedProfile(startVus, curve, curve.repeatedLength(count));
    }

    public ClosedProfile repeat(Duration duration) {
        return new ClosedProfile(startVus, curve, ProfileCurve.horizon(duration));
    }

    public int startVus() {
        return startVus;
    }

    public int endVus() {
        return endVus;
    }

    public Duration duration() {
        return Duration.ofNanos(horizon);
    }

    public int peakUsers() {
        return peakUsers;
    }

    public int targetAt(long elapsedNanos) {
        if (elapsedNanos < 0 || elapsedNanos >= horizon) {
            return 0;
        }
        long position = elapsedNanos % curve.length();
        var segment = curve.segmentAt(position);
        int from = segment.from().intValueExact();
        int to = segment.to().intValueExact();
        if (from == to) {
            return from;
        }
        var span = BigInteger.valueOf(segment.end() - segment.start());
        return BigInteger.valueOf(from).multiply(span)
                .add(BigInteger.valueOf((long) to - from).multiply(BigInteger.valueOf(position - segment.start())))
                .divide(span).intValueExact();
    }

    /** Returns the next integer transition, segment boundary or exclusive end. */
    public long nextChangeAfter(long elapsedNanos) {
        if (elapsedNanos < 0) {
            return 0;
        }
        if (elapsedNanos >= horizon - 1) {
            return horizon;
        }

        int target = targetAt(elapsedNanos);
        long low = elapsedNanos + 1;
        long position = elapsedNanos % curve.length();
        long remaining = curve.segmentAt(position).end() - position;
        long high = elapsedNanos + Math.min(remaining, horizon - elapsedNanos);

        while (low < high) {
            long mid = low + (high - low) / 2;
            if (targetAt(mid) == target) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ClosedProfile profile && startVus == profile.startVus && horizon == profile.horizon
                && curve.equals(profile.curve);
    }

    @Override
    public int hashCode() {
        return Objects.hash(startVus, curve, horizon);
    }
}
