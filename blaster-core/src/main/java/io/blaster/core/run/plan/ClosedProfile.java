package io.blaster.core.run.plan;

import java.math.BigInteger;
import java.time.Duration;

import io.blaster.core.internal.time.NanoClock;

/** A linear closed target over a half-open interval, expressed in concurrent users. */
public record ClosedProfile(int startVus, int endVus, Duration duration) {
    public ClosedProfile {
        if (startVus < 0 || endVus < 0 || NanoClock.toNanos(duration) == 0) {
            throw new IllegalArgumentException("Expected non-negative closed targets and a positive duration");
        }
    }

    public int peakUsers() {
        return Math.max(startVus, endVus);
    }

    public int targetAt(long elapsedNanos) {
        long end = duration.toNanos();
        if (elapsedNanos < 0 || elapsedNanos >= end) {
            return 0;
        }
        if (startVus == endVus) {
            return startVus;
        }
        var span = BigInteger.valueOf(end);
        return BigInteger.valueOf(startVus).multiply(span)
                .add(BigInteger.valueOf((long) endVus - startVus).multiply(BigInteger.valueOf(elapsedNanos)))
                .divide(span).intValueExact();
    }

    /** Returns the next integer transition or the exclusive end of the profile. */
    public long nextChangeAfter(long elapsedNanos) {
        long end = duration.toNanos();
        if (elapsedNanos < 0) {
            return 0;
        }
        if (elapsedNanos >= end - 1) {
            return end;
        }
        int target = targetAt(elapsedNanos);
        long low = elapsedNanos + 1;
        long high = end;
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
}
