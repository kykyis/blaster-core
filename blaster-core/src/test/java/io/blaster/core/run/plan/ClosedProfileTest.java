package io.blaster.core.run.plan;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClosedProfileTest {
    @Test
    void repeatsClosedTargetsFromTheOriginalBlockAndCutsTheLastCycle() {
        var profile = new ClosedProfile(0, 4, Duration.ofNanos(4)).repeat(Duration.ofNanos(7));
        assertEquals(3, profile.targetAt(3));
        assertEquals(0, profile.targetAt(4));
        assertEquals(2, profile.targetAt(6));
        assertEquals(7, profile.nextChangeAfter(6));
        assertEquals(0, profile.targetAt(7));
    }

    @Test
    void spikeReturnsToItsBaseline() {
        var spike = ClosedProfile.spike(1, 3, Duration.ofNanos(10), Duration.ofNanos(2), Duration.ofNanos(10));
        assertEquals(1, spike.targetAt(0));
        assertEquals(3, spike.targetAt(10));
        assertEquals(1, spike.targetAt(12));
        assertEquals(0, spike.targetAt(22));
    }

    @Test
    void stepsAtTheExactBoundaryAndRejectsInvalidSequences() {
        var span = Duration.ofNanos(10);
        var closed = new ClosedProfile(0, java.util.List.of(new ProfilePart.Hold(span),
                new ProfilePart.Step(2), new ProfilePart.Hold(span)));
        assertEquals(0, closed.targetAt(9));
        assertEquals(10, closed.nextChangeAfter(0));
        assertEquals(2, closed.targetAt(10));
        assertEquals(0, closed.targetAt(20));

        assertThrows(IllegalArgumentException.class, () -> new ClosedProfile(0, java.util.List.of()));

        assertThrows(IllegalArgumentException.class, () -> new ClosedProfile(0, java.util.List.of(
                new ProfilePart.Step(1), new ProfilePart.Step(2), new ProfilePart.Hold(span))));
        assertThrows(IllegalArgumentException.class, () -> new ClosedProfile(0, java.util.List.of(
                new ProfilePart.Hold(span), new ProfilePart.Step(1))));

        assertThrows(IllegalArgumentException.class, () -> new ClosedProfile(0, java.util.List.of(
                new ProfilePart.Hold(Duration.ofNanos(Long.MAX_VALUE)), new ProfilePart.Hold(span))));
    }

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
