package io.blaster.core.run.plan;

import java.math.BigDecimal;
import java.time.Duration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OpenProfileTest {
    @Test
    void carriesFractionalAreaThroughRepeatsAndTruncatesTheLastCycle() {
        var block = new OpenProfile(new BigDecimal("0.4"), Duration.ofSeconds(1));
        assertEquals(0, block.total());
        assertEquals(2, block.repeat(4).total());
        assertEquals(1_250_000_000L, block.repeat(4).offsetOf(0));
        assertEquals(1, block.repeat(Duration.ofMillis(3750)).total());
        assertEquals(2, block.repeat(Duration.ofMillis(3751)).total());
        assertThrows(IllegalArgumentException.class, () -> block.repeat(0));
        assertThrows(IllegalArgumentException.class, () -> block.repeat(Long.MAX_VALUE));
    }

    @Test
    void preservesPhaseAcrossSegmentsAndIncludesCrossingsBeforeAZeroTail() {
        var duration = Duration.ofSeconds(1);
        var whole = OpenProfile.linear(BigDecimal.ZERO, BigDecimal.TWO, duration.multipliedBy(2));
        var split = new OpenProfile(BigDecimal.ZERO, java.util.List.of(
                new ProfilePart.Ramp(1, duration), new ProfilePart.Ramp(2, duration)));
        assertEquals(whole.total(), split.total());
        for (long slot = 0; slot < whole.total(); slot++) {
            assertEquals(whole.offsetOf(slot), split.offsetOf(slot));
        }
        var zeroTail = new OpenProfile(new BigDecimal("0.5"), java.util.List.of(
                new ProfilePart.Hold(duration), new ProfilePart.Step(0), new ProfilePart.Hold(duration)));
        assertEquals(1, zeroTail.total());
        assertEquals(duration.toNanos(), zeroTail.offsetOf(0));
    }

    @Test
    void startsAtTheHalfSlotThresholdAndExcludesTheEnd() {
        var two = new OpenProfile(BigDecimal.valueOf(2), Duration.ofSeconds(1));
        assertEquals(2, two.total());
        assertEquals(250_000_000L, two.offsetOf(0));
        assertEquals(750_000_000L, two.offsetOf(1));
        assertEquals(0, two.dueBy(249_999_999));
        assertEquals(1, two.dueBy(250_000_000));
        assertEquals(2, two.dueBy(1_000_000_000));
        assertEquals(0, new OpenProfile(new BigDecimal("0.5"), Duration.ofSeconds(1)).total());
    }

    @Test
    void integratesLinearRateAndInvertsCrossingsAtNanosecondPrecision() {
        var ramp = OpenProfile.linear(BigDecimal.ZERO, BigDecimal.TWO, Duration.ofSeconds(2));
        assertEquals(2, ramp.total());
        assertEquals(1_000_000_000, ramp.offsetOf(0));
        assertEquals(1_732_050_808, ramp.offsetOf(1));
        assertEquals(1, ramp.dueBy(ramp.offsetOf(1) - 1));
        assertEquals(2, ramp.dueBy(ramp.offsetOf(1)));
        assertEquals(0, OpenProfile.linear(BigDecimal.ONE, BigDecimal.ZERO, Duration.ofSeconds(1)).total());
    }

    @Test
    void countsLongRangesWithoutAccumulatingTimeDrift() {
        var hour = Duration.ofHours(1);
        var tph = new OpenProfile(BigDecimal.valueOf(83), hour, hour);
        assertEquals(83, tph.total());
        assertTrue(tph.offsetOf(82) < hour.toNanos());

        var wide = new OpenProfile(BigDecimal.valueOf(2), Duration.ofDays(30));
        long position = 3_000_000;
        long offset = wide.offsetOf(position);
        assertEquals(position, wide.dueBy(offset - 1));
        assertEquals(position + 1, wide.dueBy(offset));
        assertEquals(position * 500_000_000 + 250_000_000, offset);
    }
}
