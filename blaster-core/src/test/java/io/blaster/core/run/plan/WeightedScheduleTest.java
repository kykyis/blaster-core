package io.blaster.core.run.plan;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WeightedScheduleTest {
    private static LinkedHashMap<String, Integer> weights() {
        var weights = new LinkedHashMap<String, Integer>();
        weights.put("first", 2);
        weights.put("second", 1);
        weights.put("zero", 0);
        return weights;
    }

    @Test
    void partitionsOpenSlotsWithoutRoundingOrResamplingTheRate() {
        var profile = new OpenProfile(BigDecimal.valueOf(6), Duration.ofSeconds(1));
        var group = ScenarioSchedule.openGroup(weights(), profile);
        var first = group.get(0).arrivals();
        var second = group.get(1).arrivals();
        assertEquals(4, first.total());
        assertEquals(2, second.total());
        assertEquals(0, group.get(2).arrivals().total());

        assertEquals(profile.offsetOf(0), first.offsetOf(0));
        assertEquals(profile.offsetOf(1), second.offsetOf(0));
        assertEquals(profile.offsetOf(2), first.offsetOf(1));

        assertFalse(group.get(0).currentArrival(0, profile.offsetOf(1)));
        assertTrue(group.get(1).currentArrival(0, profile.offsetOf(1)));
    }

    @Test
    void countsLargeShiftedRangesByWholePeriodsAndBoundaryPositions() {
        var order = new WeightedOrder(weights());
        long first = 999_998L;
        long end = first + 40_005;
        long expected = 0;
        for (long slot = first; slot < end; slot++) {
            if (slot % 3 != 1) {
                expected++;
            }
        }
        assertEquals(expected, order.count(0, end) - order.count(0, first));
        assertEquals(end - first - expected, order.count(1, end) - order.count(1, first));
        assertThrows(IllegalArgumentException.class, () -> new WeightedOrder(java.util.Map.of("a", 4096, "b", 1)));
    }

    @Test
    void splitsEveryClosedPrefixWithStableQuotas() {
        var group = ScenarioSchedule.closedGroup(weights(), new ClosedProfile(0, 7, Duration.ofNanos(7)));
        int previousFirst = 0;
        int previousSecond = 0;
        for (int target = 0; target <= 6; target++) {
            int first = group.get(0).targetAt(target);
            int second = group.get(1).targetAt(target);
            assertEquals(target, first + second);
            assertTrue(first >= previousFirst);
            assertTrue(second >= previousSecond);
            assertEquals(0, group.get(2).targetAt(target));
            previousFirst = first;
            previousSecond = second;
        }
        assertEquals(4, previousFirst);
        assertEquals(2, previousSecond);
    }
}
