package io.blaster.core.internal.runtime;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;

import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.OpenProfile;
import io.blaster.core.run.plan.ScenarioSchedule;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScenarioMeasurementsTest {
    @Test
    void reportsArrivalsWithoutQueryingAnOpenScheduleForItsPeak() {
        var schedule = ScenarioSchedule.open("orders", new OpenProfile(BigDecimal.ONE, Duration.ofSeconds(1)));
        var measurements = new ScenarioMeasurements(schedule, new Object(), () -> true, null);

        var snapshot = measurements.snapshot(0, 0, false);

        assertEquals(1, snapshot.arrivals().orElseThrow().plannedSlots());
        assertEquals(0, snapshot.peakTarget());
    }

    @Test
    void reportsTheMembersShareOfThePeakAndStopsAtTheClosedHorizon() {
        var weights = new LinkedHashMap<String, Integer>();
        weights.put("orders", 2);
        weights.put("payments", 1);
        var duration = Duration.ofSeconds(1);
        var schedule = ScenarioSchedule.closedGroup(weights, new ClosedProfile(6, 6, duration)).getFirst();
        var measurements = new ScenarioMeasurements(schedule, new Object(), () -> true, null);

        long end = duration.toNanos();
        var active = measurements.snapshot(end - 1, end - 1, false);
        var finished = measurements.snapshot(end, end, false);

        assertTrue(active.arrivals().isEmpty());
        assertEquals(4, active.peakTarget());
        assertEquals(4, active.targetUsers());
        assertEquals(0, finished.targetUsers());
        assertEquals(4, finished.peakTarget());
    }
}
