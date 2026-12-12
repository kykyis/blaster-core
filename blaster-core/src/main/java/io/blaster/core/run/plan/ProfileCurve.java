package io.blaster.core.run.plan;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

record ProfileCurve(List<Segment> segments, long length, BigDecimal area) {
    record Segment(long start, long end, BigDecimal from, BigDecimal to, BigDecimal prefix) {
    }

    static ProfileCurve compile(BigDecimal start, List<ProfilePart> parts) {
        if (Objects.requireNonNull(start, "start").signum() < 0) {
            throw new IllegalArgumentException("Initial profile target must be non-negative");
        }

        var segments = new ArrayList<Segment>();
        long offset = 0;
        var level = start;
        var area = BigDecimal.ZERO;
        boolean stepped = false;

        for (var part : parts) {
            if (part instanceof ProfilePart.Step step) {
                if (stepped) {
                    throw new IllegalArgumentException("Consecutive steps are unsupported");
                }
                stepped = true;
                level = step.target();
                continue;
            }

            Duration duration;
            BigDecimal target;
            switch (part) {
                case ProfilePart.Hold hold -> {
                    duration = hold.duration();
                    target = level;
                }
                case ProfilePart.Ramp ramp -> {
                    duration = ramp.duration();
                    target = ramp.target();
                }
                case ProfilePart.Step step -> throw new AssertionError(step);
            }

            long length = duration.toNanos();
            long end;
            try {
                end = Math.addExact(offset, length);
            } catch (ArithmeticException overflow) {
                throw new IllegalArgumentException("Profile duration exceeds the supported range", overflow);
            }

            segments.add(new Segment(offset, end, level, target, area));
            area = area.add(level.add(target).multiply(BigDecimal.valueOf(length)));
            level = target;
            offset = end;
            stepped = false;
        }

        if (segments.isEmpty() || stepped) {
            throw new IllegalArgumentException("A profile must contain a timed segment and cannot end in a step");
        }
        return new ProfileCurve(List.copyOf(segments), offset, area);
    }

    long repeatedLength(long count) {
        if (count < 1) {
            throw new IllegalArgumentException("Repeat count must be positive");
        }
        try {
            return Math.multiplyExact(length, count);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Repeated duration exceeds the supported range", overflow);
        }
    }

    static long horizon(Duration duration) {
        long nanos = io.blaster.core.internal.time.NanoClock.toNanos(duration);
        if (nanos == 0) {
            throw new IllegalArgumentException("Repeat duration must be positive");
        }
        return nanos;
    }

    Segment segmentAt(long offset) {
        int low = 0;
        int high = segments.size() - 1;
        while (low < high) {
            int mid = low + (high - low) / 2;
            if (offset >= segments.get(mid).end()) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return segments.get(low);
    }
}
