package io.blaster.config;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import io.blaster.core.run.plan.ProfilePart;

/** A typed set of model fields supplied by Java. Null fields inherit the lower-priority value. */
public record ModelSettings(Type type, Integer vus, BigDecimal usersPerSecond, Duration duration,
                            Integer startVus, BigDecimal startUsersPerSecond, List<ProfilePart> segments) {
    public enum Type { CLOSED, OPEN }

    public ModelSettings {
        segments = segments == null ? null : List.copyOf(segments);
    }

    public static ModelSettings closed(int users, Duration duration) {
        return new ModelSettings(Type.CLOSED, users, null, duration, null, null, null);
    }

    public static ModelSettings open(BigDecimal rate, Duration duration) {
        return new ModelSettings(Type.OPEN, null, rate, duration, null, null, null);
    }

    public static ModelSettings duration(Duration duration) {
        return new ModelSettings(null, null, null, duration, null, null, null);
    }
}
