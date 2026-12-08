package io.blaster.config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScheduledRun;

/** Explicit application registrations for scenario keys in YAML. */
public final class ScenarioRegistry {
    private final Map<String, ScenarioPlan> scenarios;

    public ScenarioRegistry(List<ScenarioPlan> registrations) {
        var indexed = new LinkedHashMap<String, ScenarioPlan>();
        for (var registration : List.copyOf(registrations)) {
            if (indexed.putIfAbsent(registration.id(), registration) != null) {
                throw new IllegalArgumentException("Duplicate scenario registration: " + registration.id());
            }
        }
        scenarios = Map.copyOf(indexed);
    }

    public ScheduledRun resolve(ClosedConfig config) {
        Objects.requireNonNull(config, "config");
        var scenario = scenarios.get(config.scenario());
        if (scenario == null) {
            throw config.error(ConfigException.Kind.SEMANTIC, "/scenarios/0/scenario", "Unknown scenario registration");
        }
        var instance = new ScenarioPlan(config.name(), scenario.scenario(), scenario.lifecycle(), scenario.users());
        return new ScheduledRun(instance, config.users(), config.maxActiveUsers(), config.duration());
    }
}
