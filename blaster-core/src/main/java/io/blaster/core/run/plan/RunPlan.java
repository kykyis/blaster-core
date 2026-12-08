package io.blaster.core.run.plan;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;

public record RunPlan(List<ScenarioPlan> scenarios, RunSettings settings,
                      Lifecycle<ScopeContext, ScopeResult> lifecycle, ClosedProfile closedProfile, OpenProfile openProfile,
                      ArrivalWait arrivalWait, Duration startDelayThreshold, List<ScenarioSchedule> schedules, Map<String, String> excludedScenarios) {
    public RunPlan {
        scenarios = List.copyOf(scenarios);
        schedules = List.copyOf(schedules);
        excludedScenarios = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(excludedScenarios));
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(lifecycle, "lifecycle");
        if (closedProfile != null && (!settings.scheduledClosed()
                || closedProfile.peakUsers() > settings.maxActiveUsers()
                || !closedProfile.duration().equals(settings.iterations().window()))) {
            throw new IllegalArgumentException("Closed profile must fit the run cap and iteration window");
        }
        if (openProfile != null && (closedProfile != null || settings.scheduledClosed()
                || settings.iterations().maxIterations() != 1
                || !openProfile.duration().equals(settings.iterations().window()))) {
            throw new IllegalArgumentException("Open arrivals require one iteration in the profile window");
        }
        if (arrivalWait != null && openProfile == null) {
            throw new IllegalArgumentException("Only open arrivals can wait for capacity");
        }
        if (startDelayThreshold != null && (openProfile == null || NanoClock.toNanos(startDelayThreshold) == 0)) {
            throw new IllegalArgumentException("Start delay threshold must be positive and requires an open profile");
        }
        var ids = new HashSet<String>();
        for (var scenario : scenarios) {
            if (!ids.add(scenario.id())) {
                throw new IllegalArgumentException("Duplicate scenario ID: " + scenario.id());
            }
        }
        if (!ids.contains(settings.scenarioId())) {
            throw new IllegalArgumentException("Unknown scenario ID: " + settings.scenarioId());
        }
        var selected = new HashSet<String>();
        long totalArrivals = 0;
        for (var entry : schedules) {
            if (!ids.contains(entry.scenarioId()) || !selected.add(entry.scenarioId())) {
                throw new IllegalArgumentException("Unknown or repeated scheduled scenario: " + entry.scenarioId());
            }
            if (entry.closed() != null && entry.closed().peakUsers() > settings.maxActiveUsers()) {
                throw new IllegalArgumentException("Closed target exceeds the run cap: " + entry.scenarioId());
            }
            if (entry.arrivals() != null) {
                try {
                    totalArrivals = Math.addExact(totalArrivals, entry.arrivals().total());
                } catch (ArithmeticException overflow) {
                    throw new IllegalArgumentException("Combined arrival count exceeds the supported range", overflow);
                }
            }
        }
        if (!schedules.isEmpty() && (closedProfile != null || openProfile != null || settings.scheduledClosed())) {
            throw new IllegalArgumentException("Select one source of admission schedules");
        }
    }

    public RunPlan(List<ScenarioPlan> scenarios, RunSettings settings, Lifecycle<ScopeContext, ScopeResult> lifecycle,
                   ClosedProfile closedProfile, OpenProfile openProfile, ArrivalWait arrivalWait, Duration threshold,
                   List<ScenarioSchedule> schedules) {
        this(scenarios, settings, lifecycle, closedProfile, openProfile, arrivalWait, threshold, schedules, Map.of());
    }

    public RunPlan withExcludedScenarios(Map<String, String> exclusions) {
        return new RunPlan(scenarios, settings, lifecycle, closedProfile, openProfile, arrivalWait, startDelayThreshold,
                schedules, exclusions);
    }

    public RunPlan(List<ScenarioPlan> scenarios, RunSettings settings, Lifecycle<ScopeContext, ScopeResult> lifecycle,
                   ClosedProfile closedProfile, OpenProfile openProfile, ArrivalWait arrivalWait, Duration threshold) {
        this(scenarios, settings, lifecycle, closedProfile, openProfile, arrivalWait, threshold, List.of());
    }

    /** Runs the selected independent profiles under one virtual user cap. */
    public static RunPlan scheduled(List<ScenarioPlan> catalog, List<ScenarioSchedule> schedules, int cap) {
        if (schedules.isEmpty()) {
            throw new IllegalArgumentException("At least one scenario schedule is required");
        }
        var settings = new RunSettings(schedules.getFirst().scenarioId(), 1, cap, IterationPolicy.ONCE);
        return new RunPlan(catalog, settings, Lifecycle.none(), null, null, null, null, schedules);
    }

    public Duration profileDuration() {
        if (!schedules.isEmpty()) {
            return schedules.stream().map(ScenarioSchedule::duration).max(Duration::compareTo).orElseThrow();
        }
        return settings.scheduledClosed() || openProfile != null ? settings.iterations().window() : null;
    }

    public RunPlan(List<ScenarioPlan> scenarios, RunSettings settings, Lifecycle<ScopeContext, ScopeResult> lifecycle,
                   ClosedProfile closedProfile, OpenProfile openProfile, ArrivalWait arrivalWait) {
        this(scenarios, settings, lifecycle, closedProfile, openProfile, arrivalWait, null);
    }

    /** Enables the pressure signal for starts delayed beyond the given threshold. */
    public RunPlan withStartDelayThreshold(Duration threshold) {
        return new RunPlan(scenarios, settings, lifecycle, closedProfile, openProfile, arrivalWait,
                Objects.requireNonNull(threshold, "threshold"), schedules, excludedScenarios);
    }

    public RunPlan(List<ScenarioPlan> scenarios, RunSettings settings, Lifecycle<ScopeContext, ScopeResult> lifecycle,
                   ClosedProfile closedProfile, OpenProfile openProfile) {
        this(scenarios, settings, lifecycle, closedProfile, openProfile, null);
    }

    public RunPlan(List<ScenarioPlan> scenarios, RunSettings settings, Lifecycle<ScopeContext, ScopeResult> lifecycle) {
        this(scenarios, settings, lifecycle, null, null);
    }

    public static RunPlan closed(ScenarioPlan scenario, int cap, ClosedProfile profile) {
        var settings = RunSettings.constantClosed(scenario.id(), Math.max(1, profile.peakUsers()), cap, profile.duration());
        return new RunPlan(List.of(scenario), settings, Lifecycle.none(), profile, null);
    }

    public static RunPlan open(ScenarioPlan scenario, int cap, OpenProfile profile) {
        return open(scenario, cap, profile, null);
    }

    public static RunPlan open(ScenarioPlan scenario, int cap, OpenProfile profile, ArrivalWait wait) {
        var settings = new RunSettings(scenario.id(), 1, cap, new IterationPolicy(1, profile.duration()));
        return new RunPlan(List.of(scenario), settings, Lifecycle.none(), null, profile, wait);
    }

    public RunPlan(List<ScenarioPlan> scenarios, RunSettings settings) {
        this(scenarios, settings, Lifecycle.none());
    }

    /** Scopes that take part in preparation, in execution-plan order. */
    public List<ScenarioPlan> preparedScenarios() {
        if (!schedules.isEmpty()) {
            return schedules.stream().map(entry -> scenario(entry.scenarioId())).toList();
        }
        return openProfile != null || settings.scheduledClosed() ? List.of(selectedScenario()) : scenarios;
    }

    public ScenarioPlan selectedScenario() {
        return scenario(settings.scenarioId());
    }

    public ScenarioPlan scenario(String id) {
        return scenarios.stream().filter(scenario -> scenario.id().equals(id)).findFirst().orElseThrow();
    }
}
