package io.blaster.core;

import java.util.Objects;
import java.util.UUID;

public record ScopeContext(UUID runId, String scenarioId, ResourceScope resources) {
    public ScopeContext {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(resources, "resources");
    }

    public <T extends AutoCloseable> T registerResource(T resource) {
        return resources.register(resource);
    }
}
