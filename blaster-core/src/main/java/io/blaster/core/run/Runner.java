package io.blaster.core.run;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadFactory;
import java.util.function.Consumer;
import java.util.function.Function;

import io.blaster.api.context.NamedClients;
import io.blaster.api.failure.Failure;
import io.blaster.core.internal.data.PoolBindings;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.lifecycle.CleanupFailures;
import io.blaster.core.internal.lifecycle.LifecycleScope;
import io.blaster.core.internal.lifecycle.RejectedSubmission;
import io.blaster.core.internal.lifecycle.ScenarioScope;
import io.blaster.core.internal.runtime.RunControl;
import io.blaster.core.internal.runtime.SessionBindings;
import io.blaster.core.internal.runtime.UserDrive;
import io.blaster.core.internal.state.RunSharedState;
import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.plan.TestPool;
import io.blaster.core.run.plan.UserClient;

import static io.blaster.api.failure.Failure.Phase.SETUP;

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
        return start(plan, externalResources, clients, handle -> {
        });
    }

    /** Publishes the handle before the coordinator can start preparing the run. */
    public RunHandle start(RunPlan plan, ResourceScope externalResources, Map<String, ?> clients,
            Consumer<RunHandle> onHandoff) {
        return start(plan, externalResources, clients, List.of(), onHandoff);
    }

    public RunHandle start(RunPlan plan, ResourceScope externalResources, Map<String, ?> clients,
            List<TestPool> pools, Consumer<RunHandle> onHandoff) {
        return start(plan, externalResources, clients, pools, List.of(), onHandoff);
    }

    public RunHandle start(RunPlan plan, ResourceScope externalResources, Map<String, ?> clients,
            List<TestPool> pools, List<UserClient<?>> sessions, Consumer<RunHandle> onHandoff) {
        Objects.requireNonNull(onHandoff, "onHandoff");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(externalResources, "externalResources");

        var shared = Map.copyOf(clients);
        var bindings = new NamedClients(shared);
        var factories = sessions.isEmpty() ? null : new SessionBindings(shared, sessions);
        var testPools = List.copyOf(pools);

        var ownership = externalResources.transferToRun();

        DeadlineTimer openedTimer = null;
        RunHandle published = null;

        try {
            var runId = UUID.randomUUID();
            var timer = timers.apply(clock);
            openedTimer = timer;

            var control = configureRun(runId, plan, timer, bindings, factories);
            var handle = new RunHandle(runId, control::stop, control::reviseClosed);
            published = handle;
            control.attach(handle::publish);
            onHandoff.accept(handle);

            coordinators.newThread(() -> runCoordinator(runId, plan, ownership, handle, control, timer, testPools))
                    .start();
            return handle;
        } catch (RuntimeException | Error failure) {
            rollbackStart(ownership, openedTimer, published, failure);
            throw failure;
        }
    }

    private RunControl configureRun(UUID runId, RunPlan plan, DeadlineTimer timer, NamedClients bindings,
            SessionBindings sessions) {
        var settings = plan.settings();
        var control = new RunControl(runId, settings.maxActiveUsers(), clock, timer,
                settings.stopGracePeriod().toNanos(), settings.stopInterruptWait().toNanos(), settings.history(),
                bindings,
                plan.profileDuration() != null ? 32 : Integer.MAX_VALUE, sessions);

        if (plan.openProfile() != null) {
            control.configureOpen(plan.openProfile(), plan.startDelayThreshold());
            control.configureSchedules(List.of(ScenarioSchedule.open(settings.scenarioId(), plan.openProfile())));
        } else if (settings.scheduledClosed()) {
            var curve = plan.closedProfile() == null
                    ? new ClosedProfile(settings.users(), settings.users(), plan.profileDuration())
                    : plan.closedProfile();
            control.configureSchedules(List.of(ScenarioSchedule.closed(settings.scenarioId(), curve)));
        } else {
            control.configureSchedules(plan.schedules());
        }

        return control;
    }

    private static void rollbackStart(ResourceScope.Ownership ownership, DeadlineTimer openedTimer,
            RunHandle published, Throwable failure) {
        var cleanup = new CleanupFailures();
        ownership.closeWith(cleanup.resourceObserver(error -> {
        }));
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
        if (published != null) {
            published.failFinalization(failure);
        }
    }

    private void runCoordinator(UUID runId, RunPlan plan, ResourceScope.Ownership ownership, RunHandle handle,
            RunControl control, DeadlineTimer timer, List<TestPool> testPools) {
        List<Failure> failures;
        try {
            failures = coordinate(runId, plan, ownership, control, timer, testPools);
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
            RunControl control, DeadlineTimer timer, List<TestPool> testPools) {
        var poolResources = new ResourceScope();
        var poolBindings = new PoolBindings(testPools, control.poolCancellation(), control::stopped, control::forceDue,
                clock, timer);
        control.poolBindings(poolBindings);
        var sharedState = new RunSharedState(runId, poolResources);
        control.sharedState(sharedState);

        LifecycleScope<ScopeContext, ScopeResult> scope = null;
        var scopes = new LinkedHashMap<String, ScenarioScope>();
        var earlyCleanup = new LinkedHashMap<String, CompletableFuture<Void>>();
        Failure failure = null;
        boolean windowOpened = false;
        String preparingScenario = null;

        try {
            try {
                scope = createRunScope(runId, plan, control, poolBindings, poolResources, sharedState);
                if (scope != null) {
                    scope.prepare();
                }

                for (var scenario : plan.preparedScenarios()) {
                    if (!control.beginPreparation()) {
                        break;
                    }
                    preparingScenario = scenario.id();
                    control.prepareScenario(preparingScenario);
                    var scenarioScope = new ScenarioScope(runId, scenario, control.clients(), control.pools());
                    scopes.put(preparingScenario, scenarioScope);
                    control.openScenario(scenarioScope);
                    preparingScenario = null;
                }
            } finally {
                control.endPreparation();
            }

            windowOpened = control.openWindow(plan.profileDuration());
            if (windowOpened) {
                failure = new UserDrive(clock, plan, control, timer, id -> {
                    var scenario = scopes.get(id);
                    var result = control.scenarioResult(id, true);
                    earlyCleanup.put(id, CompletableFuture.runAsync(
                            () -> closeScenario(scenario, result, control),
                            RejectedSubmission.withFallback(Thread::startVirtualThread)));
                }).run();
            }
        } catch (Throwable cause) {
            failure = preparationFailed(control, preparingScenario, cause);
        } finally {
            Thread.interrupted();

            try {
                control.beginCleanup(failure);
            } finally {
                closeScopes(plan, control, scopes, earlyCleanup, windowOpened, scope, poolResources, ownership);
            }
        }
        return control.finish();
    }

    private static LifecycleScope<ScopeContext, ScopeResult> createRunScope(UUID runId, RunPlan plan,
            RunControl control, PoolBindings poolBindings, ResourceScope poolResources, RunSharedState sharedState)
            throws Exception {
        if (!control.beginPreparation()) {
            return null;
        }

        var pools = poolBindings.prepareRun(poolResources);
        if (control.stopped()) {
            return null;
        }

        control.installPools(pools);
        var resources = new ResourceScope(pools, sharedState.run());
        return new LifecycleScope<>(new ScopeContext(runId, null, resources, control.clients()),
                plan.lifecycle(), resources);
    }

    private static Failure preparationFailed(RunControl control, String preparingScenario, Throwable cause) {
        var reason = cause instanceof InterruptedException && control.forceDue()
                ? "RUN_STOP"
                : ActionExecutor.exceptionReason(cause);
        var failure = new Failure(reason, SETUP, cause);
        control.failScenario(preparingScenario, failure);
        if (cause instanceof Error && !(cause instanceof AssertionError)) {
            control.abort(failure, null);
        }
        return failure;
    }

    private static void closeScopes(RunPlan plan, RunControl control, LinkedHashMap<String, ScenarioScope> scopes,
            Map<String, CompletableFuture<Void>> earlyCleanup, boolean windowOpened,
            LifecycleScope<ScopeContext, ScopeResult> scope, ResourceScope poolResources,
            ResourceScope.Ownership ownership) {
        var cleanup = control.runCleanup();
        Consumer<Error> onFatal = error -> control.abort(
                new Failure(ActionExecutor.exceptionReason(error), cleanup.all().getLast().phase(), error),
                null);

        for (var entry : scopes.reversed().entrySet()) {
            var id = entry.getKey();
            var early = earlyCleanup.get(id);
            if (early != null) {
                cleanup.closeResource(early::join, onFatal);
            } else {
                var ran = windowOpened
                        && (!plan.schedules().isEmpty() || id.equals(plan.settings().scenarioId()));
                closeScenario(entry.getValue(), control.scenarioResult(id, ran), control);
            }
        }

        if (scope != null) {
            scope.close(control.runScopeResult(), cleanup, onFatal);
        }
        poolResources.closeWith(cleanup.resourceObserver(onFatal));
        ownership.closeWith(cleanup.resourceObserver(onFatal));
    }

    private static void closeScenario(ScenarioScope scenario, ScopeResult result, RunControl control) {
        var cleanup = control.runCleanup();
        scenario.close(result, cleanup, error -> control.abort(
                new Failure(ActionExecutor.exceptionReason(error), cleanup.all().getLast().phase(), error), null));
        var failure = cleanup.primary(result.failure());
        control.finishScenario(scenario.plan().id(), result.failure() == null && failure != null
                ? new ScopeResult(failure)
                : result);
    }
}
