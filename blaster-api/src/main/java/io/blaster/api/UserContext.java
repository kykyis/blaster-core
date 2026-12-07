package io.blaster.api;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class UserContext {
    private final UUID runId;
    private final String scenarioId;
    private final long vuId;
    private final UserVariables vars = new UserVariables();
    private final Consumer<AutoCloseable> resources;
    private final Supplier<Optional<Duration>> remainingBudget;
    private final Map<String, ?> clients;

    public UserContext(UUID runId, String scenarioId, long vuId) {
        this(runId, scenarioId, vuId, resource -> {
            throw new IllegalStateException("User context has no resource scope");
        });
    }

    public UserContext(UUID runId, String scenarioId, long vuId, Consumer<AutoCloseable> resources) {
        this(runId, scenarioId, vuId, resources, Optional::empty);
    }

    public UserContext(UUID runId, String scenarioId, long vuId, Consumer<AutoCloseable> resources,
                       Supplier<Optional<Duration>> remainingBudget) {
        this(runId, scenarioId, vuId, resources, remainingBudget, Map.of());
    }

    public UserContext(UUID runId, String scenarioId, long vuId, Consumer<AutoCloseable> resources,
                       Supplier<Optional<Duration>> remainingBudget, Map<String, ?> clients) {
        this.clients = Map.copyOf(clients);
        this.remainingBudget = Objects.requireNonNull(remainingBudget, "remainingBudget");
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

    public Optional<Duration> remainingBudget() {
        return remainingBudget.get();
    }

    public <T> T client(String name, Class<T> type) {
        Objects.requireNonNull(type, "type");
        Object client = clients.get(Objects.requireNonNull(name, "name"));
        if (client == null) {
            throw new IllegalArgumentException("Unknown client: " + name);
        }
        if (!type.isInstance(client)) {
            throw new IllegalArgumentException("Client '" + name + "' is " + client.getClass().getName()
                    + ", requested " + type.getName());
        }
        return type.cast(client);
    }

    public <T extends AutoCloseable> T registerResource(T resource) {
        resources.accept(Objects.requireNonNull(resource, "resource"));
        return resource;
    }
}
