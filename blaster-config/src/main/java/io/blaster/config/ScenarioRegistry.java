package io.blaster.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScenarioSchedule;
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
        if (config.entries().size() != 1) {
            throw new IllegalArgumentException("Expected one scenario");
        }
        var entry = config.entries().getFirst();
        var scenario = bind(config, entry, 0);
        if (entry.model().open() != null) {
            return ScheduledRun.open(scenario, config.maxActiveUsers(), entry.model().open());
        }
        return new ScheduledRun(scenario, entry.model().users(), config.maxActiveUsers(),
                entry.model().duration(), entry.model().closed());
    }

    public RunPlan resolvePlan(ClosedConfig config) {
        if (config.entries().size() == 1) {
            return resolve(config).plan();
        }
        var catalog = new ArrayList<ScenarioPlan>();
        var schedules = new ArrayList<ScenarioSchedule>();
        for (int i = 0; i < config.entries().size(); i++) {
            var entry = config.entries().get(i);
            catalog.add(bind(config, entry, i));
            var model = entry.model();
            schedules.add(model.open() == null ? ScenarioSchedule.closed(entry.name(), model.closedCurve())
                    : ScenarioSchedule.open(entry.name(), model.open()));
        }
        return RunPlan.scheduled(catalog, schedules, config.maxActiveUsers());
    }

    private ScenarioPlan bind(ClosedConfig config, ClosedConfig.Entry entry, int index) {
        var registration = scenarios.get(entry.scenario());
        if (registration == null) {
            throw config.error(ConfigException.Kind.SEMANTIC, "/scenarios/" + index + "/scenario", "Unknown scenario registration");
        }
        for (var name : registration.requiredClients()) {
            if (!config.clients().containsKey(name)) {
                throw config.error(ConfigException.Kind.SEMANTIC, "/clients/" + RunYaml.escape(name),
                        "Missing required client '" + name + "'");
            }
        }
        var scenario = registration.scenario();
        return new ScenarioPlan(entry.name(), scenario.scenario(), scenario.lifecycle(), scenario.users());
    }
}
