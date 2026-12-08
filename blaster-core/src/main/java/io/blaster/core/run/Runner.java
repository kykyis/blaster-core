package io.blaster.core.run;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.function.Function;

import io.blaster.api.failure.Failure;
import io.blaster.api.context.NamedClients;
import io.blaster.core.internal.lifecycle.CleanupFailures;
import io.blaster.core.internal.lifecycle.LifecycleScope;
import io.blaster.core.internal.lifecycle.ResourceScopeAccess;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.internal.lifecycle.ScenarioScope;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.internal.runtime.VuWork;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.IterationExecutor;
import io.blaster.core.internal.runtime.RunControl;
import io.blaster.core.internal.runtime.VirtualUser;
import io.blaster.core.internal.runtime.VuAdmission;
import io.blaster.core.internal.runtime.VuControl;
import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.result.ActionResult;
import io.blaster.core.run.result.VuResult;

import static io.blaster.api.failure.Failure.Phase.BODY;
import static io.blaster.api.failure.Failure.Phase.SETUP;
import static io.blaster.api.failure.Failure.Phase.START_VU;

public final class Runner {
    private final NanoClock clock;
    private final ThreadFactory coordinators;
    private final Function<NanoClock, DeadlineTimer> timers;

    public Runner() {
        this(NanoClock.system());
    }

    Runner(NanoClock clock) {
        this(clock, Thread.ofVirtual().name("blaster-run-", 1).factory());
    }

    Runner(NanoClock clock, ThreadFactory coordinators) {
        this(clock, coordinators, DeadlineTimer::scheduled);
    }

    Runner(NanoClock clock, ThreadFactory coordinators, Function<NanoClock, DeadlineTimer> timers) {
        this.clock = clock;
        this.coordinators = coordinators;
        this.timers = timers;
    }

    public RunHandle start(RunPlan plan) {
        return start(plan, new ResourceScope());
    }

    /**
     * Takes ownership of the supplied resources before preparing the run.
     * Each scope can be transferred once, and registration into it ends at handoff.
     */
    public RunHandle start(RunPlan plan, ResourceScope externalResources) {
        return start(plan, externalResources, Map.of());
    }

    public RunHandle start(RunPlan plan, ResourceScope externalResources, Map<String, ?> clients) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(externalResources, "externalResources");
        var bindings = new NamedClients(clients);
        var ownership = externalResources.transferToRun();
        DeadlineTimer openedTimer = null;
        try {
            var runId = UUID.randomUUID();
            var timer = timers.apply(clock);
            openedTimer = timer;
            var settings = plan.settings();
            var control = new RunControl(runId, settings.maxActiveUsers(), clock, timer,
                    settings.stopGracePeriod().toNanos(), settings.stopInterruptWait().toNanos(), settings.history(), bindings);
            var handle = new RunHandle(control::stop);
            control.attach(handle::publish);
            coordinators.newThread(() -> runCoordinator(runId, plan, ownership, handle, control, timer)).start();
            return handle;
        } catch (RuntimeException | Error failure) {
            var cleanup = new CleanupFailures();
            ResourceScopeAccess.close(ownership, cleanup, error -> {});
            for (var item : cleanup.all()) {
                if (item.cause() != failure) {
                    failure.addSuppressed(item.cause());
                }
            }
            if (openedTimer != null) {
                try {
                    openedTimer.close();
                } catch (RuntimeException | Error timerFailure) {
                    if (timerFailure != failure) {
                        failure.addSuppressed(timerFailure);
                    }
                }
            }
            if (cleanup.interrupted()) {
                Thread.currentThread().interrupt();
            }
            throw failure;
        }
    }

    private void runCoordinator(UUID runId, RunPlan plan, ResourceScope.Ownership ownership, RunHandle handle,
                                RunControl control, DeadlineTimer timer) {
        List<Failure> failures;
        try {
            failures = coordinate(runId, plan, ownership, control, timer);
        } catch (Throwable failure) {
            try {
                timer.close();
            } catch (Throwable closing) {
                if (closing != failure) {
                    failure.addSuppressed(closing);
                }
            }
            handle.failFinalization(failure);
            return;
        }

        try {
            timer.close();
        } catch (Throwable closing) {
            failures = new ArrayList<>(failures);
            failures.add(new Failure(ActionExecutor.exceptionReason(closing), Failure.Phase.RESOURCE_CLOSE, closing));
        }
        handle.finishCleanup(failures);
    }

    private List<Failure> coordinate(UUID runId, RunPlan plan, ResourceScope.Ownership ownership,
                                     RunControl control, DeadlineTimer timer) {
        var resources = new ResourceScope();
        var scope = new LifecycleScope<>(new ScopeContext(runId, null, resources, control.clients()), plan.lifecycle(), resources);
        var scopes = new ArrayList<ScenarioScope>();
        var cleanup = new CleanupFailures();
        Failure failure = null;
        boolean windowOpened = false;
        try {
            try {
                if (control.beginPreparation()) {
                    scope.prepare();
                }
                for (var scenario : plan.scenarios()) {
                    if (!control.beginPreparation()) {
                        break;
                    }
                    var scenarioScope = new ScenarioScope(runId, scenario, control.clients());
                    scopes.add(scenarioScope);
                    scenarioScope.prepare();
                }
            } finally {
                control.endPreparation();
            }
            windowOpened = control.openWindow();
            if (windowOpened) {
                failure = runUsers(plan, control, timer);
            }
        } catch (Throwable cause) {
            var reason = cause instanceof InterruptedException && control.forceDue()
                    ? "RUN_STOP" : ActionExecutor.exceptionReason(cause);
            failure = new Failure(reason, SETUP, cause);
            if (cause instanceof Error && !(cause instanceof AssertionError)) {
                control.abort(failure, null);
            }
        } finally {
            Thread.interrupted();
            try {
                control.beginCleanup(failure);
            } finally {
                java.util.function.Consumer<Error> onFatal = error -> control.abort(
                        new Failure(ActionExecutor.exceptionReason(error), cleanup.all().getLast().phase(), error), null);
                for (var scenario : scopes.reversed()) {
                    var scenarioResult = windowOpened && scenario.plan().id().equals(plan.settings().scenarioId())
                            ? control.scopeResult(failure) : new ScopeResult(null);
                    scenario.close(scenarioResult, cleanup, onFatal);
                }
                scope.close(control.scopeResult(cleanup.primary(failure)), cleanup, onFatal);
                ResourceScopeAccess.close(ownership, cleanup, onFatal);
            }
        }
        return control.finish(cleanup.all());
    }

    private Failure runUsers(RunPlan plan, RunControl control, DeadlineTimer timer) {
        var settings = plan.settings();
        var scenario = plan.selectedScenario();
        var slots = control.slots();
        Map<Long, VirtualUser<VuResult>> active = new LinkedHashMap<>();
        var readyToJoin = new LinkedBlockingQueue<Long>();
        long startedAt = control.windowStart();
        Failure failure = null;
        for (int i = 0; i < settings.users(); i++) {
            boolean last = i + 1 == settings.users();
            var launch = slots.launch(scenario.id(), (user, reservedAt) -> {
                var state = new VuControl(control, clock, reservedAt, settings.vuTimeout());
                control.register(user.vuId(), state);
                var actions = new ActionExecutor(clock, state.lock(), state::currentCancellation,
                        result -> control.record(result.inScenario(user.scenarioId()), ActionResult::summary),
                        control.actionObserver());
                var work = new VuWork(new IterationExecutor(actions), scenario.scenario(), user, scenario.users(),
                        settings.iterations(), clock, startedAt, control, state);
                var vu = new VirtualUser<>(user, work::run, () -> readyToJoin.add(user.vuId()));
                state.arm(vu.thread(), timer);
                if (last) {
                    control.completeUserAdmission();
                }
                return vu;
            });
            if (launch.status() != VuAdmission.Status.STARTED) {
                control.discard(launch.id());
                if (launch.status() != VuAdmission.Status.ADMISSION_CLOSED) {
                    failure = new Failure(launch.status().name(), START_VU, launch.cause());
                    if (launch.cause() instanceof Error error && !(error instanceof AssertionError)) {
                        control.abort(failure, null);
                    }
                }
                break;
            }
            active.put(launch.id(), launch.user());
        }

        control.completeUserAdmission();

        boolean interrupted = false;
        while (!active.isEmpty()) {
            long id;
            try {
                id = readyToJoin.take();
            } catch (InterruptedException ignored) {
                interrupted = true;
                continue;
            }

            var user = active.get(id);
            try {
                user.join();
            } catch (InterruptedException ignored) {
                interrupted = true;
                readyToJoin.add(id);
                continue;
            }
            active.remove(id);
            VuResult outcome = null;
            try {
                outcome = user.outcome().toCompletableFuture().join();
                if (failure == null && outcome.status() == VuResult.Status.FAILED) {
                    failure = outcome.failure();
                }
            } catch (CompletionException exception) {
                if (failure == null) {
                    failure = new Failure(ActionExecutor.exceptionReason(exception.getCause()),
                            BODY, exception.getCause());
                }
            } finally {
                control.confirmExit(id, user, outcome);
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return failure;
    }
}
