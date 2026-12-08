package io.blaster.config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScheduledRun;

/** Explicit application registrations for scenario keys in YAML. */
public final class ScenarioRegistry {
    /** A scenario and the named clients it needs before any setup or iteration runs. */
    public record Registration(ScenarioPlan scenario, List<String> requiredClients) {
        public Registration {
            Objects.requireNonNull(scenario, "scenario");
            requiredClients = List.copyOf(requiredClients);
            if (requiredClients.stream().anyMatch(String::isBlank)) {
                throw new IllegalArgumentException("Required client names must not be blank");
            }
        }
    }

    private final Map<String, Registration> scenarios;

    public ScenarioRegistry(List<ScenarioPlan> registrations) {
        this(registrations.stream().map(scenario -> new Registration(scenario, List.of())).toArray(Registration[]::new));
    }

    public static ScenarioRegistry registered(Registration... registrations) {
        return new ScenarioRegistry(registrations);
    }

    private ScenarioRegistry(Registration[] registrations) {
        var indexed = new LinkedHashMap<String, Registration>();
        for (var registration : registrations) {
            var id = registration.scenario().id();
            if (indexed.putIfAbsent(id, registration) != null) {
                throw new IllegalArgumentException("Duplicate scenario registration: " + id);
            }
        }
        scenarios = Map.copyOf(indexed);
    }

    public ScheduledRun resolve(ClosedConfig config) {
        Objects.requireNonNull(config, "config");
        var registration = scenarios.get(config.scenario());
        if (registration == null) {
            throw config.error(ConfigException.Kind.SEMANTIC, "/scenarios/0/scenario", "Unknown scenario registration");
        }
        for (var name : registration.requiredClients()) {
            if (!config.clients().containsKey(name)) {
                throw config.error(ConfigException.Kind.SEMANTIC, "/clients/" + RunYaml.escape(name),
                        "Missing required client '" + name + "'");
            }
        }
        var scenario = registration.scenario();
        var instance = new ScenarioPlan(config.name(), scenario.scenario(), scenario.lifecycle(), scenario.users());
        if (config.openProfile() != null) {
            return ScheduledRun.open(instance, config.maxActiveUsers(), config.openProfile());
        }
        return new ScheduledRun(instance, config.users(), config.maxActiveUsers(), config.duration(), config.closedProfile());
    }
}
