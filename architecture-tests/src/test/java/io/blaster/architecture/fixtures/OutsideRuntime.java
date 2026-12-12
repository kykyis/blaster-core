package io.blaster.architecture.fixtures;

import java.time.Instant;

public final class OutsideRuntime {
    public static long wallClock() {
        return System.currentTimeMillis();
    }

    public static Instant timestamp() {
        return Instant.now();
    }
}
