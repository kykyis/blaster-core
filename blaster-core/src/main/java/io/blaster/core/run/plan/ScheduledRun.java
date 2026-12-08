package io.blaster.core.run.plan;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/** The Java request for a single constant closed scenario. */
public record ScheduledRun(ScenarioPlan scenario, int users, int maxActiveUsers, Duration duration) {
    public ScheduledRun {
        Objects.requireNonNull(scenario, "scenario");
        RunSettings.constantClosed(scenario.id(), users, maxActiveUsers, duration);
    }

    public RunPlan plan() {
        return new RunPlan(List.of(scenario), RunSettings.constantClosed(scenario.id(), users, maxActiveUsers, duration));
    }
}
