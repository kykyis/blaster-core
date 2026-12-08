package io.blaster.core.internal.lifecycle;

import java.util.UUID;
import java.util.function.Consumer;

import io.blaster.api.context.NamedClients;
import io.blaster.api.data.NamedDataPools;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.plan.ScenarioPlan;

public final class ScenarioScope {
    private final ScenarioPlan plan;
    private final LifecycleScope<ScopeContext, ScopeResult> lifecycle;

    public ScenarioScope(UUID runId, ScenarioPlan plan) {
        this(runId, plan, NamedClients.empty());
    }

    public ScenarioScope(UUID runId, ScenarioPlan plan, NamedClients clients) {
        this(runId, plan, clients, NamedDataPools.empty());
    }

    public ScenarioScope(UUID runId, ScenarioPlan plan, NamedClients clients, NamedDataPools pools) {
        this.plan = plan;
        var resources = new ResourceScope(pools);
        var context = new ScopeContext(runId, plan.id(), resources, clients);
        this.lifecycle = new LifecycleScope<>(context, plan.lifecycle(), resources);
    }

    public ScenarioPlan plan() {
        return plan;
    }

    public void prepare() throws Exception {
        lifecycle.prepare();
    }

    public void close(ScopeResult result, CleanupFailures failures, Consumer<Error> onFatal) {
        lifecycle.close(result, failures, onFatal);
    }
}
