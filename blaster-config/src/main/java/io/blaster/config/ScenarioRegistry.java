package io.blaster.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.blaster.api.Disabled;
import io.blaster.bootstrap.PoolRequirement;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.plan.ScheduledRun;

/** Explicit application registrations for scenario keys in YAML. */
public final class ScenarioRegistry {
    /** A scenario and the named clients it needs before any setup or iteration runs. */
    public record Registration(ScenarioPlan scenario, List<String> requiredClients, Class<?> implementation,
            ModelSettings defaults) {
        public Registration(ScenarioPlan scenario, List<String> requiredClients) {
            this(scenario, requiredClients, scenario.scenario().getClass());
        }

        public Registration(ScenarioPlan scenario, List<String> requiredClients, Class<?> implementation) {
            this(scenario, requiredClients, implementation, null);
        }

        public Registration {
            Objects.requireNonNull(scenario, "scenario");
            Objects.requireNonNull(implementation, "implementation");
            requiredClients = List.copyOf(requiredClients);
            if (requiredClients.stream().anyMatch(String::isBlank)) {
                throw new IllegalArgumentException("Required client names must not be blank");
            }
        }
    }

    private final Map<String, Registration> scenarios;
    private final Map<String, List<PoolRequirement>> requiredPools;
    private final List<PoolRequirement> runPools;

    public ScenarioRegistry(List<ScenarioPlan> registrations) {
        this(registrations.stream().map(scenario -> new Registration(scenario, List.of()))
                .toArray(Registration[]::new));
    }

    public static ScenarioRegistry registered(Registration... registrations) {
        return new ScenarioRegistry(registrations);
    }

    public static ScenarioRegistry registered(Map<String, List<PoolRequirement>> pools, List<PoolRequirement> runPools,
            Registration... registrations) {
        return new ScenarioRegistry(registrations, pools, runPools);
    }

    private ScenarioRegistry(Registration[] registrations) {
        this(registrations, Map.of(), List.of());
    }

    private ScenarioRegistry(Registration[] registrations, Map<String, List<PoolRequirement>> pools,
            List<PoolRequirement> runPools) {
        var indexed = new LinkedHashMap<String, Registration>();
        for (var registration : registrations) {
            var id = registration.scenario().id();
            if (indexed.putIfAbsent(id, registration) != null) {
                throw new IllegalArgumentException("Duplicate scenario registration: " + id);
            }
        }
        scenarios = Map.copyOf(indexed);
        var requirements = new LinkedHashMap<String, List<PoolRequirement>>();
        pools.forEach((key, entries) -> {
            if (!scenarios.containsKey(key)) {
                throw new IllegalArgumentException("Unknown scenario registration for pool requirements: " + key);
            }
            requirements.put(key, List.copyOf(entries));
        });
        requiredPools = Map.copyOf(requirements);
        this.runPools = List.copyOf(runPools);
    }

    public ScheduledRun resolve(ClosedConfig config) {
        if (config.entries().size() != 1 || !config.groups().isEmpty()) {
            throw new IllegalArgumentException("Expected one scenario");
        }
        var entry = config.entries().getFirst();
        var scenario = bind(config, entry);
        if (entry.model().open() != null) {
            return ScheduledRun.open(scenario, config.maxActiveUsers(), entry.model().open());
        }
        return new ScheduledRun(scenario, entry.model().users(), config.maxActiveUsers(),
                entry.model().duration(), entry.model().closed());
    }

    public RunPlan resolvePlan(ClosedConfig config) {
        if (config.entries().size() == 1 && config.groups().isEmpty()) {
            return resolve(config).plan().withExcludedScenarios(config.exclusions());
        }
        var catalog = new ArrayList<ScenarioPlan>();
        var schedules = new LinkedHashMap<String, ScenarioSchedule>();
        for (int i = 0; i < config.entries().size(); i++) {
            var entry = config.entries().get(i);
            catalog.add(bind(config, entry));
            var model = entry.model();
            if (model != null) {
                schedules.put(entry.name(),
                        model.open() == null
                                ? ScenarioSchedule.closed(entry.name(), model.closedCurve())
                                : ScenarioSchedule.open(entry.name(), model.open()));
            }
        }
        for (int i = 0; i < config.groups().size(); i++) {
            var group = config.groups().get(i);
            var model = group.model();
            try {
                var members = model.open() == null
                        ? ScenarioSchedule.closedGroup(group.weights(), model.closedCurve())
                        : ScenarioSchedule.openGroup(group.weights(), model.open());
                members.forEach(member -> schedules.put(member.scenarioId(), member));
            } catch (IllegalArgumentException invalid) {
                throw config.scheduleError(ConfigException.Kind.SEMANTIC, "/groups/" + group.index() + "/members",
                        invalid.getMessage());
            }
        }
        try {
            return RunPlan.scheduled(catalog, catalog.stream().map(scenario -> schedules.get(scenario.id())).toList(),
                    config.maxActiveUsers()).withExcludedScenarios(config.exclusions());
        } catch (IllegalArgumentException invalid) {
            throw config.scheduleError(ConfigException.Kind.SEMANTIC, "/scenarios", invalid.getMessage());
        }
    }

    Map<String, List<PoolRequirement>> poolRequirements(ClosedConfig config) {
        var requirements = new LinkedHashMap<String, List<PoolRequirement>>();
        for (var entry : config.entries()) {
            var registration = lookup(config, entry.scenario(), "/scenarios/" + entry.index());
            requirements.put(entry.name(), requiredPools.getOrDefault(registration.scenario().id(), List.of()));
        }
        return requirements;
    }

    List<PoolRequirement> runPools() {
        return runPools;
    }

    private ScenarioPlan bind(ClosedConfig config, ClosedConfig.Entry entry) {
        var path = "/scenarios/" + entry.index() + (config.profile() == null ? "/scenario" : "/path");
        var registration = lookup(config, entry.scenario(), path);
        for (var name : registration.requiredClients()) {
            if (!config.clients().containsKey(name)) {
                throw config.error(ConfigException.Kind.SEMANTIC, "/clients/" + RunYaml.escape(name),
                        "Missing required client '" + name + "'");
            }
        }
        var scenario = registration.scenario();
        return new ScenarioPlan(entry.name(), scenario.scenario(), scenario.lifecycle(), scenario.users());
    }

    String disabledReason(String key, boolean external) {
        var matches = matching(key, external);
        if (matches.size() != 1) {
            return null;
        }
        var annotation = matches.getFirst().implementation().getAnnotation(Disabled.class);
        return annotation == null ? null : annotation.value();
    }

    ModelSettings defaults(String key, boolean external) {
        var matches = matching(key, external);
        return matches.size() == 1 ? matches.getFirst().defaults() : null;
    }

    private List<Registration> matching(String key, boolean external) {
        if (external) {
            return scenarios.values().stream().filter(entry -> entry.implementation().getName().equals(key)).toList();
        }
        var registration = scenarios.get(key);
        return registration == null ? List.of() : List.of(registration);
    }

    private Registration lookup(ClosedConfig config, String key, String path) {
        var matches = matching(key, config.profile() != null);
        if (matches.size() == 1) {
            return matches.getFirst();
        }
        var reason = matches.isEmpty() ? "Unknown scenario registration" : "Ambiguous registered scenario class";
        throw config.scheduleError(ConfigException.Kind.SEMANTIC, path, reason);
    }
}
