package io.blaster.core.run.plan;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ScenarioScheduleTest {
    @Test
    void reportsThePeakOfAClosedProfile() {
        var profile = ClosedProfile.spike(2, 7, Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1));
        var schedule = ScenarioSchedule.closed("work", profile);

        assertEquals(7, schedule.peakTarget());
    }

    @Test
    void reportsEachMembersShareOfTheClosedPeak() {
        var weights = new LinkedHashMap<String, Integer>();
        weights.put("first", 2);
        weights.put("second", 1);
        weights.put("zero", 0);

        var group = ScenarioSchedule.closedGroup(weights, new ClosedProfile(0, 7, Duration.ofSeconds(1)));

        assertEquals(5, group.get(0).peakTarget());
        assertEquals(2, group.get(1).peakTarget());
        assertEquals(0, group.get(2).peakTarget());
    }

    @Test
    void rejectsPeakQueriesForOpenSchedules() {
        var profile = new OpenProfile(BigDecimal.ONE, Duration.ofSeconds(1));
        var schedule = ScenarioSchedule.open("work", profile);
        var group = ScenarioSchedule.openGroup(new LinkedHashMap<>(Map.of("work", 1, "other", 2)), profile);

        assertRequiresClosedSchedule(schedule);
        assertRequiresClosedSchedule(group.getFirst());
    }

    @Test
    void customProfilesKeepTheirClosedAndOpenModes() {
        var parts = List.<ProfilePart>of(new ProfilePart.Hold(Duration.ofSeconds(1)));
        var closed = ScenarioSchedule.custom("closed", () -> new CustomProfile.Closed(3, parts));
        var open = ScenarioSchedule.custom("open", () -> new CustomProfile.Open(BigDecimal.ONE, Duration.ofSeconds(1),
                parts));

        assertEquals(3, closed.peakTarget());
        assertRequiresClosedSchedule(open);
    }

    private static void assertRequiresClosedSchedule(ScenarioSchedule schedule) {
        var failure = assertThrows(IllegalStateException.class, schedule::peakTarget);

        assertTrue(failure.getMessage().contains("closed schedule"));
    }
}
