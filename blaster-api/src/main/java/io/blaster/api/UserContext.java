package io.blaster.api;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

public final class UserContext {
    private final UUID runId;
    private final String scenarioId;
    private final long vuId;
    private final UserVariables vars = new UserVariables();
    private final Consumer<AutoCloseable> resources;

    public UserContext(UUID runId, String scenarioId, long vuId) {
        this(runId, scenarioId, vuId, resource -> {
            throw new IllegalStateException("User context has no resource scope");
        });
    }

    public UserContext(UUID runId, String scenarioId, long vuId, Consumer<AutoCloseable> resources) {
        this.runId = Objects.requireNonNull(runId, "runId");
        this.scenarioId = Objects.requireNonNull(scenarioId, "scenarioId");
        this.vuId = vuId;
        this.resources = Objects.requireNonNull(resources, "resources");
    }

    public UUID runId() {
        return runId;
    }

    public String scenarioId() {
        return scenarioId;
    }

    public long vuId() {
        return vuId;
    }

    public UserVariables vars() {
        return vars;
    }

    public <T extends AutoCloseable> T registerResource(T resource) {
        resources.accept(Objects.requireNonNull(resource, "resource"));
        return resource;
    }
}
