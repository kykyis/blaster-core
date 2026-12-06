package io.blaster.core;

import java.util.ArrayList;
import java.util.Objects;
import java.util.UUID;

import io.blaster.api.Failure;

import static io.blaster.api.Failure.Phase.SETUP;

public final class Runner {
    RunHandle start(RunPlan plan) {
        return start(plan, new ResourceScope());
    }

    RunHandle start(RunPlan plan, ResourceScope externalResources) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(externalResources, "externalResources");
        var runId = UUID.randomUUID();
        var handle = new RunHandle();
        Thread.ofVirtual().name("blaster-run/" + runId).start(() -> coordinate(runId, plan, externalResources, handle));
        return handle;
    }

    private void coordinate(UUID runId, RunPlan plan, ResourceScope externalResources, RunHandle handle) {
        var resources = new ResourceScope();
        var scope = new LifecycleScope<>(new ScopeContext(runId, null, resources), plan.lifecycle(), resources);
        var scopes = new ArrayList<ScenarioScope>();
        var cleanup = new CleanupFailures();
        Failure failure = null;
        try {
            scope.prepare();
            for (var scenario : plan.scenarios()) {
                var scenarioScope = new ScenarioScope(runId, scenario);
                scopes.add(scenarioScope);
                scenarioScope.prepare();
            }
        } catch (Throwable cause) {
            failure = new Failure(ActionExecutor.exceptionReason(cause), SETUP, cause);
        } finally {
            for (var scenario : scopes.reversed()) {
                scenario.close(new ScopeResult(cleanup.primary(failure)), cleanup, error -> {});
            }
            scope.close(new ScopeResult(cleanup.primary(failure)), cleanup, error -> {});
            externalResources.close(cleanup, error -> {});
        }
        var primary = cleanup.primary(failure);
        handle.finish(new RunOutcome(runId, primary == null ? RunOutcome.Status.COMPLETED : RunOutcome.Status.FAILED,
                RunOutcome.Window.NOT_STARTED, primary, cleanup.all()));
    }
}
