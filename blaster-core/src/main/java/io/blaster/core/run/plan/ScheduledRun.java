package io.blaster.core.run.plan;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/** The Java request for a single constant closed scenario. */
public record ScheduledRun(ScenarioPlan scenario, int users, int maxActiveUsers, Duration duration, ClosedProfile closedProfile) {
    public ScheduledRun {
        Objects.requireNonNull(scenario, "scenario");
        if (closedProfile == null) {
            RunSettings.constantClosed(scenario.id(), users, maxActiveUsers, duration);
        } else if (closedProfile.peakUsers() != users || !closedProfile.duration().equals(duration)
                || maxActiveUsers < Math.max(1, users)) {
            throw new IllegalArgumentException("Invalid closed profile and cap");
        }
    }

    public ScheduledRun(ScenarioPlan scenario, int users, int maxActiveUsers, Duration duration) {
        this(scenario, users, maxActiveUsers, duration, null);
    }

    public RunPlan plan() {
        if (closedProfile != null) {
            return RunPlan.closed(scenario, maxActiveUsers, closedProfile);
        }
        return new RunPlan(List.of(scenario), RunSettings.constantClosed(scenario.id(), users, maxActiveUsers, duration));
    }
}
