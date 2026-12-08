package io.blaster.core.run.plan;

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
