package io.blaster.core;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import io.blaster.api.Failure;

import static io.blaster.api.Failure.Phase.BODY;
import static io.blaster.api.Failure.Phase.SETUP;
import static io.blaster.api.Failure.Phase.START_VU;

public final class Runner {
    private static final Duration JOIN_POLL = Duration.ofMillis(1);
    private final NanoClock clock;

    public Runner() {
        this(NanoClock.system());
    }

    Runner(NanoClock clock) {
        this.clock = clock;
    }

    public RunHandle start(RunPlan plan) {
        return start(plan, new ResourceScope());
    }

    public RunHandle start(RunPlan plan, ResourceScope externalResources) {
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
        Map<Long, VuResult> users = new LinkedHashMap<>();
        RunOutcome.Window window = RunOutcome.Window.NOT_STARTED;
        Failure failure = null;
        try {
            scope.prepare();
            for (var scenario : plan.scenarios()) {
                var scenarioScope = new ScenarioScope(runId, scenario);
                scopes.add(scenarioScope);
                scenarioScope.prepare();
            }
            failure = runUsers(runId, plan, users);
            window = RunOutcome.Window.COMPLETE;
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
                window, primary, cleanup.all(), users));
    }

    private Failure runUsers(UUID runId, RunPlan plan, Map<Long, VuResult> results) {
        var settings = plan.settings();
        var scenario = plan.selectedScenario();
        var slots = new VuAdmission(new Object(), runId, settings.maxActiveUsers());
        Map<Long, VirtualUser<VuResult>> active = new LinkedHashMap<>();
        long startedAt = clock.now();
        Failure failure = null;
        for (int i = 0; i < settings.users(); i++) {
            var launch = slots.launch(scenario.id(), user -> {
                var actions = new ActionExecutor(clock, () -> null, record -> {});
                var work = new VuWork(new IterationExecutor(actions), scenario.scenario(), user, scenario.users(),
                        settings.iterations(), clock, startedAt);
                return new VirtualUser<>(user, work::run);
            });
            if (launch.status() != VuAdmission.Status.STARTED) {
                failure = new Failure(launch.status().name(), START_VU, launch.cause());
                break;
            }
            active.put(launch.id(), launch.user());
        }

        boolean interrupted = false;
        while (!active.isEmpty()) {
            var entries = active.entrySet().iterator();
            while (entries.hasNext()) {
                var entry = entries.next();
                try {
                    if (!slots.confirmExit(entry.getKey(), JOIN_POLL)) {
                        continue;
                    }
                } catch (InterruptedException ignored) {
                    interrupted = true;
                    continue;
                }
                entries.remove();
                try {
                    var outcome = entry.getValue().outcome().toCompletableFuture().join();
                    results.put(entry.getKey(), outcome);
                    if (failure == null && outcome.status() == VuResult.Status.FAILED) {
                        failure = outcome.failure();
                    }
                } catch (CompletionException exception) {
                    if (failure == null) {
                        failure = new Failure(ActionExecutor.exceptionReason(exception.getCause()),
                                BODY, exception.getCause());
                    }
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return failure;
    }
}
