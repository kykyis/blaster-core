package io.blaster.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.OpenProfile;

/** Unbound configuration for a scheduled run. */
public record ClosedConfig(Path source, int maxActiveUsers, List<Entry> entries, List<Group> groups,
        Map<String, Position> positions, Map<String, Client> clients, Origin profile, Map<String, String> exclusions,
        DataConfiguration data) {
    public ClosedConfig {
        entries = List.copyOf(entries);
        groups = List.copyOf(groups);
        exclusions = Collections.unmodifiableMap(new LinkedHashMap<>(exclusions));
        positions = Map.copyOf(positions);
        clients = Collections.unmodifiableMap(new LinkedHashMap<>(clients));
    }

    public ClosedConfig(Path source, int cap, List<Entry> entries, List<Group> groups,
            Map<String, Position> positions, Map<String, Client> clients, Origin profile,
            Map<String, String> exclusions) {
        this(source, cap, entries, groups, positions, clients, profile, exclusions, DataConfiguration.EMPTY);
    }

    public record Origin(Path source, Map<String, Position> positions) {
        public Origin {
            positions = Map.copyOf(positions);
        }
    }

    public ClosedConfig(Path source, int cap, List<Entry> entries, List<Group> groups,
            Map<String, Position> positions, Map<String, Client> clients) {
        this(source, cap, entries, groups, positions, clients, null, Map.of());
    }

    public ClosedConfig(Path source, String name, String scenario, int users, int maxActiveUsers, Duration duration,
            Map<String, Position> positions, Map<String, Client> clients, ClosedProfile closed, OpenProfile open) {
        this(source, maxActiveUsers, List.of(new Entry(name, scenario, new Model(users, duration, closed, open))),
                List.of(),
                positions, clients);
    }

    public record Entry(String name, String scenario, Model model, int index) {
        public Entry(String name, String scenario, Model model) {
            this(name, scenario, model, 0);
        }
    }

    public record Group(String name, Model model, Map<String, Integer> weights, int index) {
        public Group {
            weights = Collections.unmodifiableMap(new LinkedHashMap<>(weights));
        }
    }

    public record Model(int users, Duration duration, ClosedProfile closed, OpenProfile open) {
        public ClosedProfile closedCurve() {
            return closed == null ? new ClosedProfile(users, users, duration) : closed;
        }
    }

    public String name() {
        return entries.getFirst().name();
    }

    public String scenario() {
        return entries.getFirst().scenario();
    }

    public int users() {
        return entries.getFirst().model().users();
    }

    public Duration duration() {
        return entries.getFirst().model().duration();
    }

    public ClosedProfile closedProfile() {
        return entries.getFirst().model().closed();
    }

    public OpenProfile openProfile() {
        return entries.getFirst().model().open();
    }

    public record Client(String protocol, String baseUrl, String environmentVariable,
            Map<String, Object> settings, Map<String, String> environmentVariables) {
        public Client {
            settings = Map.copyOf(settings);
            environmentVariables = Map.copyOf(environmentVariables);
        }

        public Client(String protocol, String baseUrl) {
            this(protocol, baseUrl, null);
        }

        public Client(String protocol, String baseUrl, String environmentVariable) {
            this(protocol, baseUrl, environmentVariable, Map.of("baseUrl", baseUrl),
                    environmentVariable == null ? Map.of() : Map.of("baseUrl", environmentVariable));
        }

        @Override
        public String toString() {
            return "Client[protocol=" + protocol + "]";
        }
    }

    public record Position(int line, int column) {
    }

    ConfigException scheduleError(ConfigException.Kind kind, String pointer, String message) {
        if (profile == null) {
            return error(kind, pointer, message);
        }
        var position = profile.positions().getOrDefault(pointer, new Position(1, 1));
        return new ConfigException(kind, profile.source(), pointer, position.line(), position.column(), message);
    }

    ConfigException error(ConfigException.Kind kind, String pointer, String message) {
        var position = positions.getOrDefault(pointer, new Position(1, 1));
        return new ConfigException(kind, source, pointer, position.line(), position.column(), message);
    }
}
