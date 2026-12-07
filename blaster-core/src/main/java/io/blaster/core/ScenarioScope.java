package io.blaster.core;

import java.util.UUID;
import java.util.function.Consumer;

import io.blaster.api.NamedClients;
import io.blaster.core.run.plan.ScenarioPlan;

final class ScenarioScope {
    private final ScenarioPlan plan;
    private final LifecycleScope<ScopeContext, ScopeResult> lifecycle;

    ScenarioScope(UUID runId, ScenarioPlan plan) {
        this(runId, plan, NamedClients.empty());
    }

    ScenarioScope(UUID runId, ScenarioPlan plan, NamedClients clients) {
        this.plan = plan;
        var resources = new ResourceScope();
        var context = new ScopeContext(runId, plan.id(), resources, clients);
        this.lifecycle = new LifecycleScope<>(context, plan.lifecycle(), resources);
    }

    ScenarioPlan plan() {
        return plan;
    }

    void prepare() throws Exception {
        lifecycle.prepare();
    }

    void close(ScopeResult result, CleanupFailures failures, Consumer<Error> onFatal) {
        lifecycle.close(result, failures, onFatal);
    }
}
