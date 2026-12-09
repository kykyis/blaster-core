package io.blaster.core.internal.lifecycle;

import java.util.UUID;
import java.util.function.Consumer;

import io.blaster.api.context.NamedClients;
import io.blaster.api.data.NamedDataPools;
import io.blaster.api.state.ScopedState;
import io.blaster.core.internal.data.PoolBindings;
import io.blaster.core.internal.state.RunSharedState;
import io.blaster.core.internal.runtime.RunControl;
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

    public void prepare(PoolBindings bindings, RunSharedState state, RunControl run) throws Exception {
        var pools = bindings.prepareScenario(plan.id(), poolResources);
        if (!run.stopped()) {
            bind(pools, state.prepareScenario(plan.id(), poolResources));
            prepare();
        }
    }

    public void close(ScopeResult result, CleanupFailures failures, Consumer<Error> onFatal) {
        lifecycle.close(result, failures, onFatal);
        ResourceScopeAccess.close(poolResources, failures, onFatal);
    }
}
