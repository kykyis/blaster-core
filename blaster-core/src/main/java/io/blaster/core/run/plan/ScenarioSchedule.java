package io.blaster.core.run.plan;

import java.time.Duration;
import java.util.Objects;

/** One instance selected from the scenario catalog and its admission profile. */
public record ScenarioSchedule(String scenarioId, ClosedProfile closed, OpenProfile open) {
    public ScenarioSchedule {
        if (Objects.requireNonNull(scenarioId, "scenarioId").isBlank() || (closed == null) == (open == null)) {
            throw new IllegalArgumentException("Expected a scenario ID and one profile");
        }
    }

    public static ScenarioSchedule closed(String id, ClosedProfile profile) {
        return new ScenarioSchedule(id, profile, null);
    }

    public static ScenarioSchedule open(String id, OpenProfile profile) {
        return new ScenarioSchedule(id, null, profile);
    }

    public Duration duration() {
        return closed == null ? open.duration() : closed.duration();
    }
}
