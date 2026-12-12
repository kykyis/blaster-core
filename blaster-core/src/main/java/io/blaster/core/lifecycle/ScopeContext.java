package io.blaster.core.lifecycle;

import java.util.Objects;
import java.util.UUID;

import io.blaster.api.context.NamedClients;
import io.blaster.api.data.DataPool;
import io.blaster.api.state.ScopedState;

public record ScopeContext(UUID runId, String scenarioId, ResourceScope resources, NamedClients clients) {
    public ScopeContext(UUID runId, String scenarioId, ResourceScope resources) {
        this(runId, scenarioId, resources, NamedClients.empty());
    }

    public ScopeContext {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(resources, "resources");
        Objects.requireNonNull(clients, "clients");
    }

    public <T> T client(String name, Class<T> type) {
        return clients.require(name, type);
    }

    public DataPool pool(String name) {
        return resources.dataPools().require(name);
    }

    public ScopedState vars() {
        return resources.sharedState();
    }

    public <T extends AutoCloseable> T registerResource(T resource) {
        return resources.register(resource);
    }
}
