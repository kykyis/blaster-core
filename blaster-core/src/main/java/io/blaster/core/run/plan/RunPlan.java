package io.blaster.core.run.plan;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;

public record RunPlan(List<ScenarioPlan> scenarios, RunSettings settings,
                      Lifecycle<ScopeContext, ScopeResult> lifecycle) {
    public RunPlan {
        scenarios = List.copyOf(scenarios);
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(lifecycle, "lifecycle");
        var ids = new HashSet<String>();
        for (var scenario : scenarios) {
            if (!ids.add(scenario.id())) {
                throw new IllegalArgumentException("Duplicate scenario ID: " + scenario.id());
            }
        }
        if (!ids.contains(settings.scenarioId())) {
            throw new IllegalArgumentException("Unknown scenario ID: " + settings.scenarioId());
        }
    }

    public RunPlan(List<ScenarioPlan> scenarios, RunSettings settings) {
        this(scenarios, settings, Lifecycle.none());
    }

    public ScenarioPlan selectedScenario() {
        return scenarios.stream().filter(scenario -> scenario.id().equals(settings.scenarioId()))
                .findFirst().orElseThrow();
    }
}
