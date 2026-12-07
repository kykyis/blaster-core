package io.blaster.core.internal.time;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NanoClockTest {
    @Test
    void calculatesElapsedAcrossWraparound() {
        assertEquals(2, NanoClock.elapsed(Long.MAX_VALUE, Long.MIN_VALUE + 1));
        assertEquals(0, NanoClock.elapsed(42, 42));
        assertEquals(-1, NanoClock.elapsed(Long.MIN_VALUE, Long.MAX_VALUE));
        assertEquals(42, new NanoClock(() -> 42).now());
    }

    @Test
    void validatesConfiguredIntervals() {
        assertEquals(Long.MAX_VALUE, NanoClock.toNanos(Duration.ofNanos(Long.MAX_VALUE)));
        assertEquals(0, NanoClock.toNanos(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> NanoClock.toNanos(Duration.ofNanos(-1)));
        assertThrows(IllegalArgumentException.class,
                () -> NanoClock.toNanos(Duration.ofNanos(Long.MAX_VALUE).plusNanos(1)));
    }
}
