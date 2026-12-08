package io.blaster.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.OpenProfile;

/** Unbound settings for a single scheduled YAML run. */
public record ClosedConfig(Path source, String name, String scenario, int users, int maxActiveUsers,
                           Duration duration, Map<String, Position> positions, Map<String, Client> clients, ClosedProfile closedProfile, OpenProfile openProfile) {
    public ClosedConfig {
        positions = Map.copyOf(positions);
        clients = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(clients));
    }

    public record Client(String protocol, String baseUrl) {}

    public record Position(int line, int column) {}

    ConfigException error(ConfigException.Kind kind, String pointer, String message) {
        var position = positions.getOrDefault(pointer, new Position(1, 1));
        return new ConfigException(kind, source, pointer, position.line(), position.column(), message);
    }
}
