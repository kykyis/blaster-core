package io.blaster.core.run;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadFactory;
import java.util.function.Function;
import java.util.function.Consumer;

import io.blaster.api.data.DataPool;
import io.blaster.api.data.NamedDataPools;
import io.blaster.core.internal.data.ExclusivePool;
import io.blaster.core.internal.data.IndexedPool;
import io.blaster.core.internal.data.PrefetchPool;
import io.blaster.core.internal.data.SequentialPool;
import io.blaster.core.run.plan.PoolOptions.Strategy;
import io.blaster.core.run.plan.TestPool;
import io.blaster.api.failure.Failure;
import io.blaster.api.context.NamedClients;
import io.blaster.core.internal.lifecycle.CleanupFailures;
import io.blaster.core.internal.lifecycle.LifecycleScope;
import io.blaster.core.internal.lifecycle.ResourceScopeAccess;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.internal.lifecycle.ScenarioScope;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.runtime.RunControl;
import io.blaster.core.internal.runtime.UserDrive;
import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.plan.RunPlan;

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
        return start(plan, externalResources, clients, handle -> {});
    }

    /** Publishes the handle before the coordinator can start preparing the run. */
    public RunHandle start(RunPlan plan, ResourceScope externalResources, Map<String, ?> clients,
                           Consumer<RunHandle> onHandoff) {
        return start(plan, externalResources, clients, List.of(), onHandoff);
    }

    public RunHandle start(RunPlan plan, ResourceScope externalResources, Map<String, ?> clients,
                           List<TestPool> pools, Consumer<RunHandle> onHandoff) {
        Objects.requireNonNull(onHandoff, "onHandoff");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(externalResources, "externalResources");
        var bindings = new NamedClients(clients);
        var testPools = List.copyOf(pools);
        var ownership = externalResources.transferToRun();
        DeadlineTimer openedTimer = null;
        RunHandle published = null;
        try {
            var runId = UUID.randomUUID();
            var timer = timers.apply(clock);
            openedTimer = timer;
            var settings = plan.settings();
            var control = new RunControl(runId, settings.maxActiveUsers(), clock, timer,
                    settings.stopGracePeriod().toNanos(), settings.stopInterruptWait().toNanos(), settings.history(), bindings,
                    plan.profileDuration() != null ? 32 : Integer.MAX_VALUE);
            if (plan.openProfile() != null) {
                control.configureOpen(plan.openProfile(), plan.startDelayThreshold());
            }
            if (plan.openProfile() != null) {
                control.configureSchedules(List.of(ScenarioSchedule.open(settings.scenarioId(), plan.openProfile())));
            } else if (settings.scheduledClosed()) {
                var curve = plan.closedProfile() == null
                        ? new ClosedProfile(settings.users(), settings.users(), plan.profileDuration()) : plan.closedProfile();
                control.configureSchedules(List.of(ScenarioSchedule.closed(settings.scenarioId(), curve)));
            } else {
                control.configureSchedules(plan.schedules());
            }
            var handle = new RunHandle(runId, control::stop, control::reviseClosed);
            published = handle;
            control.attach(handle::publish);
            onHandoff.accept(handle);
            coordinators.newThread(() -> runCoordinator(runId, plan, ownership, handle, control, timer, testPools)).start();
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
            if (published != null) {
                published.failFinalization(failure);
            }
            throw failure;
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
        LifecycleScope<ScopeContext, ScopeResult> scope = null;
        var scopes = new ArrayList<ScenarioScope>();
        var cleanup = new CleanupFailures();
        Failure failure = null;
        boolean windowOpened = false;
        String preparingScenario = null;
        try {
            try {
                if (control.beginPreparation()) {
                    var pools = preparePools(testPools, poolResources, control, timer);
                    if (testPools.isEmpty() || !control.stopped()) {
                        control.installPools(pools);
                        var resources = new ResourceScope(pools);
                        scope = new LifecycleScope<>(new ScopeContext(runId, null, resources, control.clients()),
                                plan.lifecycle(), resources);
                        scope.prepare();
                    }
                }
                for (var scenario : plan.preparedScenarios()) {
                    if (!control.beginPreparation()) {
                        break;
                    }
                    preparingScenario = scenario.id();
                    control.prepareScenario(preparingScenario);
                    var scenarioScope = new ScenarioScope(runId, scenario, control.clients(), control.pools());
                    scopes.add(scenarioScope);
                    scenarioScope.prepare();
                    preparingScenario = null;
                }
            } finally {
                control.endPreparation();
            }
            windowOpened = control.openWindow(plan.profileDuration());
            if (windowOpened) {
                failure = new UserDrive(clock, plan, control, timer).run();
            }
        } catch (Throwable cause) {
            var reason = cause instanceof InterruptedException && control.forceDue()
                    ? "RUN_STOP" : ActionExecutor.exceptionReason(cause);
            failure = new Failure(reason, SETUP, cause);
            control.failScenario(preparingScenario, failure);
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
                    var id = scenario.plan().id();
                    var scenarioResult = control.scenarioResult(id, windowOpened && (!plan.schedules().isEmpty() || id.equals(plan.settings().scenarioId())));
                    int before = cleanup.all().size();
                    scenario.close(scenarioResult, cleanup, onFatal);
                    var failures = cleanup.all();
                    control.finishScenario(id, scenarioResult.failure() == null && failures.size() > before
                            ? new ScopeResult(failures.get(before)) : scenarioResult);
                }
                if (scope != null) {
                    scope.close(control.scopeResult(cleanup.primary(failure)), cleanup, onFatal);
                }
                ResourceScopeAccess.close(poolResources, cleanup, onFatal);
                ResourceScopeAccess.close(ownership, cleanup, onFatal);
            }
        }
        return control.finish(cleanup.all());
    }

    private NamedDataPools preparePools(List<TestPool> pools, ResourceScope resources, RunControl control,
                                        DeadlineTimer timer) throws Exception {
        if (pools.isEmpty()) {
            return NamedDataPools.empty();
        }
        var bindings = new LinkedHashMap<String, DataPool>();
        for (var pool : pools) {
            if (control.stopped()) {
                break;
            }
            if (bindings.containsKey(pool.name())) {
                throw new IllegalArgumentException("Duplicate resolved pool: " + pool.name());
            }
            var cursor = control.poolCancellation().track(pool.cursor().open());
            if (pool.options().strategy() == Strategy.EXCLUSIVE) {
                bindings.put(pool.name(), resources.register(ExclusivePool.load(pool, cursor, clock, timer, control::forceDue)));
            } else if (pool.options().snapshot()) {
                bindings.put(pool.name(), resources.register(IndexedPool.load(pool, cursor)));
            } else if (pool.options().prefetch() != null) {
                var prefetch = resources.register(new PrefetchPool(pool, cursor));
                cursor.onCancel(prefetch::stopDelivery);
                prefetch.start();
                bindings.put(pool.name(), prefetch);
            } else {
                bindings.put(pool.name(), resources.register(new SequentialPool(pool.name(), pool.schema(), cursor)));
            }
        }
        return new NamedDataPools(bindings);
    }
}
