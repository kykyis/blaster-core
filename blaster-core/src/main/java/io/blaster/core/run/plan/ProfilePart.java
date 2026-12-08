package io.blaster.core.run.plan;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Objects;

import io.blaster.core.internal.time.NanoClock;

/** A part in a closed target or open rate profile, using the units of its model. */
public sealed interface ProfilePart {
    record Hold(Duration duration) implements ProfilePart {
        public Hold {
            requireSpan(duration);
        }
    }

    record Ramp(BigDecimal target, Duration duration) implements ProfilePart {
        public Ramp {
            requireTarget(target);
            requireSpan(duration);
        }

        public Ramp(int target, Duration duration) {
            this(BigDecimal.valueOf(target), duration);
        }
    }

    record Step(BigDecimal target) implements ProfilePart {
        public Step {
            requireTarget(target);
        }

        public Step(int target) {
            this(BigDecimal.valueOf(target));
        }
    }

    private static void requireTarget(BigDecimal target) {
        if (Objects.requireNonNull(target, "target").signum() < 0) {
            throw new IllegalArgumentException("Profile target must be non-negative");
        }
    }

    private static void requireSpan(Duration duration) {
        if (NanoClock.toNanos(duration) == 0) {
            throw new IllegalArgumentException("Segment duration must be positive");
        }
    }
}
