package io.blaster.core;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

public record RunPlan(List<ScenarioPlan> scenarios, Lifecycle<ScopeContext, ScopeResult> lifecycle) {
    public RunPlan {
        scenarios = List.copyOf(scenarios);
        Objects.requireNonNull(lifecycle, "lifecycle");
        var ids = new HashSet<String>();
        for (var scenario : scenarios) {
            if (!ids.add(scenario.id())) {
                throw new IllegalArgumentException("Duplicate scenario ID: " + scenario.id());
            }
        }
    }

    public RunPlan(List<ScenarioPlan> scenarios) {
        this(scenarios, Lifecycle.none());
    }
}
