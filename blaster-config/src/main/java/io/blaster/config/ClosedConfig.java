package io.blaster.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.OpenProfile;

/** Unbound configuration for a scheduled run. */
public record ClosedConfig(Path source, int maxActiveUsers, java.util.List<Entry> entries,
                           Map<String, Position> positions, Map<String, Client> clients) {
    public ClosedConfig {
        entries = java.util.List.copyOf(entries);
        positions = Map.copyOf(positions);
        clients = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(clients));
    }

    public ClosedConfig(Path source, String name, String scenario, int users, int maxActiveUsers, Duration duration,
                        Map<String, Position> positions, Map<String, Client> clients, ClosedProfile closed, OpenProfile open) {
        this(source, maxActiveUsers, java.util.List.of(new Entry(name, scenario, new Model(users, duration, closed, open))),
                positions, clients);
    }

    public record Entry(String name, String scenario, Model model) {}

    public record Model(int users, Duration duration, ClosedProfile closed, OpenProfile open) {
        public ClosedProfile closedCurve() {
            return closed == null ? new ClosedProfile(users, users, duration) : closed;
        }
    }

    public String name() { return entries.getFirst().name(); }
    public String scenario() { return entries.getFirst().scenario(); }
    public int users() { return entries.getFirst().model().users(); }
    public Duration duration() { return entries.getFirst().model().duration(); }
    public ClosedProfile closedProfile() { return entries.getFirst().model().closed(); }
    public OpenProfile openProfile() { return entries.getFirst().model().open(); }

    public record Client(String protocol, String baseUrl) {}

    public record Position(int line, int column) {}

    ConfigException error(ConfigException.Kind kind, String pointer, String message) {
        var position = positions.getOrDefault(pointer, new Position(1, 1));
        return new ConfigException(kind, source, pointer, position.line(), position.column(), message);
    }
}
