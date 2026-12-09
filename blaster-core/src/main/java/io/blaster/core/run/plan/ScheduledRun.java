package io.blaster.core.run.plan;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/** The Java request for one scheduled scenario. */
public record ScheduledRun(ScenarioPlan scenario, int users, int maxActiveUsers, Duration duration,
        ClosedProfile closedProfile, OpenProfile openProfile) {
    public ScheduledRun {
        Objects.requireNonNull(scenario, "scenario");
        if (openProfile != null) {
            if (closedProfile != null || users != 0 || maxActiveUsers <= 0
                    || !openProfile.duration().equals(duration)) {
                throw new IllegalArgumentException("Invalid open profile and cap");
            }
        } else if (closedProfile == null) {
            RunSettings.constantClosed(scenario.id(), users, maxActiveUsers, duration);
        } else if (closedProfile.peakUsers() != users || !closedProfile.duration().equals(duration)
                || maxActiveUsers < Math.max(1, users)) {
            throw new IllegalArgumentException("Invalid closed profile and cap");
        }
    }

    public ScheduledRun(ScenarioPlan scenario, int users, int maxActiveUsers, Duration duration) {
        this(scenario, users, maxActiveUsers, duration, null, null);
    }

    public ScheduledRun(ScenarioPlan scenario, int users, int maxActiveUsers, Duration duration,
            ClosedProfile profile) {
        this(scenario, users, maxActiveUsers, duration, profile, null);
    }

    public static ScheduledRun open(ScenarioPlan scenario, int cap, OpenProfile profile) {
        return new ScheduledRun(scenario, 0, cap, profile.duration(), null, profile);
    }

    public RunPlan plan() {
        if (openProfile != null) {
            return RunPlan.open(scenario, maxActiveUsers, openProfile);
        }
        if (closedProfile != null) {
            return RunPlan.closed(scenario, maxActiveUsers, closedProfile);
        }
        return new RunPlan(List.of(scenario),
                RunSettings.constantClosed(scenario.id(), users, maxActiveUsers, duration));
    }
}
