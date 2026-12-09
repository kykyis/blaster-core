package io.blaster.api.context;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

import io.blaster.api.data.AcquireResult;
import io.blaster.api.data.DataPool;
import io.blaster.api.data.NamedDataPools;
import io.blaster.api.state.ScopedState;

public final class UserContext {
    @FunctionalInterface
    public interface PoolAcquirer {
        AcquireResult acquire(DataPool pool, Supplier<Optional<Duration>> remainingBudget) throws InterruptedException;
    }

    private final PoolAcquirer poolAcquirer;
    private final UUID runId;
    private final String scenarioId;
    private final long vuId;
    private final UserVariables vars;
    private final Consumer<AutoCloseable> resources;
    private final Supplier<Optional<Duration>> remainingBudget;
    private final NamedClients clients;
    private final NamedDataPools pools;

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
        this(runId, scenarioId, vuId, resources, remainingBudget, new NamedClients(clients));
    }

    public UserContext(UUID runId, String scenarioId, long vuId, Consumer<AutoCloseable> resources,
                       Supplier<Optional<Duration>> remainingBudget, NamedClients clients) {
        this(runId, scenarioId, vuId, resources, remainingBudget, clients, NamedDataPools.empty());
    }

    public UserContext(UUID runId, String scenarioId, long vuId, Consumer<AutoCloseable> resources,
                       Supplier<Optional<Duration>> remainingBudget, NamedClients clients, NamedDataPools pools) {
        this(runId, scenarioId, vuId, resources, remainingBudget, clients, pools, (pool, budget) -> {
            throw new IllegalStateException("User context has no exclusive pool access");
        });
    }

    public UserContext(UUID runId, String scenarioId, long vuId, Consumer<AutoCloseable> resources,
                       Supplier<Optional<Duration>> remainingBudget, NamedClients clients, NamedDataPools pools,
                       PoolAcquirer poolAcquirer) {
        this(runId, scenarioId, vuId, resources, remainingBudget, clients, pools, poolAcquirer, ScopedState.EMPTY);
    }

    public UserContext(UUID runId, String scenarioId, long vuId, Consumer<AutoCloseable> resources,
                       Supplier<Optional<Duration>> remainingBudget, NamedClients clients, NamedDataPools pools,
                       PoolAcquirer poolAcquirer, ScopedState state) {
        this.vars = new UserVariables(state);
        this.poolAcquirer = Objects.requireNonNull(poolAcquirer, "poolAcquirer");
        this.pools = Objects.requireNonNull(pools, "pools");
        this.clients = Objects.requireNonNull(clients, "clients");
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
        return clients.require(name, type);
    }

    public DataPool pool(String name) {
        return pools.require(name);
    }

    /** Acquires a row and keeps it owned by this user until release or user cleanup. */
    public AcquireResult acquire(String name) throws InterruptedException {
        return poolAcquirer.acquire(pool(name), remainingBudget);
    }

    public <T extends AutoCloseable> T registerResource(T resource) {
        resources.accept(Objects.requireNonNull(resource, "resource"));
        return resource;
    }
}
