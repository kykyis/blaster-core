package io.blaster.core.run.plan;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClosedProfileTest {
    @Test
    void findsIntegerTransitionsOnBothSlopesFromAbsoluteOffsets() {
        var up = new ClosedProfile(0, 4, Duration.ofNanos(100));
        assertEquals(0, up.targetAt(0));
        assertEquals(25, up.nextChangeAfter(0));
        assertEquals(3, up.targetAt(98));
        assertEquals(100, up.nextChangeAfter(98));
        assertEquals(0, up.targetAt(100));

        var down = new ClosedProfile(4, 0, Duration.ofNanos(100));
        assertEquals(4, down.targetAt(0));
        assertEquals(1, down.nextChangeAfter(0));
        assertEquals(3, down.targetAt(1));
        assertEquals(26, down.nextChangeAfter(12));
        assertEquals(0, down.targetAt(99));

        var zero = new ClosedProfile(0, 0, Duration.ofNanos(Long.MAX_VALUE));
        assertEquals(Long.MAX_VALUE, zero.nextChangeAfter(100));
        assertEquals(0, zero.targetAt(Long.MAX_VALUE - 1));
    }
}
