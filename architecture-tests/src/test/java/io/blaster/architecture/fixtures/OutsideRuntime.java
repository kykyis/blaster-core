package io.blaster.architecture.fixtures;

public final class OutsideRuntime {
    public static long wallClock() {
        return System.currentTimeMillis();
    }
}
