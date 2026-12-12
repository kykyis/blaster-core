package io.blaster.core.internal.lifecycle;

import java.util.UUID;
import java.util.function.Consumer;

import io.blaster.api.context.NamedClients;
import io.blaster.api.data.NamedDataPools;
import io.blaster.api.state.ScopedState;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.plan.ScenarioPlan;

public final class ScenarioScope {
    private final ScenarioPlan plan;
    private final UUID runId;
    private final NamedClients clients;
    private final ResourceScope poolResources = new ResourceScope();
    private LifecycleScope<ScopeContext, ScopeResult> lifecycle;

    public ScenarioScope(UUID runId, ScenarioPlan plan) {
        this(runId, plan, NamedClients.empty());
    }

    public ScenarioScope(UUID runId, ScenarioPlan plan, NamedClients clients) {
        this(runId, plan, clients, NamedDataPools.empty());
    }

    public ScenarioScope(UUID runId, ScenarioPlan plan, NamedClients clients, NamedDataPools pools) {
        this.runId = runId;
        this.plan = plan;
        this.clients = clients;
        bind(pools, ScopedState.EMPTY);
    }

    private void bind(NamedDataPools pools, ScopedState state) {
        var resources = new ResourceScope(pools, state);
        var context = new ScopeContext(runId, plan.id(), resources, clients);
        this.lifecycle = new LifecycleScope<>(context, plan.lifecycle(), resources);
    }

    public ScenarioPlan plan() {
        return plan;
    }

    public void prepare() throws Exception {
        lifecycle.prepare();
    }

    public ResourceScope poolResources() {
        return poolResources;
    }

    public void prepare(NamedDataPools pools, ScopedState state) throws Exception {
        bind(pools, state);
        prepare();
    }

    public void close(ScopeResult result, CleanupFailures failures, Consumer<Error> onFatal) {
        lifecycle.close(result, failures, onFatal);
        poolResources.closeWith(failures.resourceObserver(onFatal));
    }
}
