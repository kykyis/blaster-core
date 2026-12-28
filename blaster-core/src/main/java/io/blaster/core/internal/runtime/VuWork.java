package io.blaster.core.internal.runtime;

import java.util.ArrayList;
import java.util.List;

import io.blaster.api.Scenario;
import io.blaster.api.context.UserContext;
import io.blaster.api.failure.Failure;
import io.blaster.api.state.ScopedState;
import io.blaster.core.internal.data.ExclusivePool;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.IterationExecutor;
import io.blaster.core.internal.lifecycle.CleanupFailures;
import io.blaster.core.internal.lifecycle.LifecycleScope;
import io.blaster.core.internal.scheduling.ScheduleWindow;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.result.IterationResult;
import io.blaster.core.run.result.VuResult;

import static io.blaster.api.failure.Failure.Phase.SETUP;

public final class VuWork {
    private final IterationExecutor executor;
    private final Scenario scenario;
    private final UserContext identity;
    private final Lifecycle<UserContext, VuResult> hooks;
    private UserContext user;
    private final IterationPolicy policy;
    private final NanoClock clock;
    private final ScheduleWindow window;
    private final RunControl run;
    private final VuControl control;
    private final long dueAt;

    public VuWork(IterationExecutor executor, Scenario scenario, UserContext user) {
        this(executor, scenario, user, Lifecycle.none());
    }

    public VuWork(IterationExecutor executor, Scenario scenario, UserContext identity,
            Lifecycle<UserContext, VuResult> hooks) {
        this(executor, scenario, identity, hooks, IterationPolicy.ONCE, NanoClock.system(), 0);
    }

    public VuWork(IterationExecutor executor, Scenario scenario, UserContext identity,
            Lifecycle<UserContext, VuResult> hooks,
            IterationPolicy policy, NanoClock clock, long windowStart) {
        this(executor, scenario, identity, hooks, policy, clock, windowStart,
                new RunControl(identity.runId(), 1));
    }

    public VuWork(IterationExecutor executor, Scenario scenario, UserContext identity,
            Lifecycle<UserContext, VuResult> hooks,
            IterationPolicy policy, NanoClock clock, long windowStart, RunControl run) {
        this(executor, scenario, identity, hooks, policy, clock, windowStart, run, new VuControl(run));
    }

    public VuWork(IterationExecutor executor, Scenario scenario, UserContext identity,
            Lifecycle<UserContext, VuResult> hooks,
            IterationPolicy policy, NanoClock clock, long windowStart, RunControl run, VuControl control) {
        this(executor, scenario, identity, hooks, policy, clock, windowStart, run, control, -1);
    }

    VuWork(IterationExecutor executor, Scenario scenario, UserContext identity, Lifecycle<UserContext, VuResult> hooks,
            IterationPolicy policy, NanoClock clock, long windowStart, RunControl run, VuControl control, long dueAt) {
        this.run = run;
        this.control = control;
        this.dueAt = dueAt;
        this.policy = policy;
        this.clock = clock;
        this.window = policy.window() == null ? null : new ScheduleWindow(windowStart, policy.window());

        this.executor = executor;
        this.scenario = scenario;
        this.identity = identity;
        this.hooks = hooks;
    }

    public VuResult run() {
        VuResult result = null;
        boolean fatal = false;
        var cleanup = run.userCleanup();
        var iterations = new ArrayList<IterationResult>();
        var counts = new ResultCounter();
        var resources = new ResourceScope();
        LifecycleScope<UserContext, VuResult> scope = null;
        var phase = SETUP;

        try {
            if (run.admit(() -> control.currentCancellation() == null)) {
                scope = prepareUser(resources);
                scope.prepare();

                phase = Failure.Phase.BODY;
                result = executeIterations(iterations, counts);
            } else {
                result = stoppedBeforeFirstIteration();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            result = new VuResult(VuResult.Status.CANCELLED, new Failure("INTERRUPTED", phase, exception), iterations,
                    List.of(), null, counts.snapshot());
        } catch (Exception | AssertionError failure) {
            result = new VuResult(VuResult.Status.FAILED,
                    new Failure(ActionExecutor.exceptionReason(failure), phase, failure), iterations, List.of(), null,
                    counts.snapshot());
        } catch (Error error) {
            fatal = true;
            var failure = new Failure(ActionExecutor.exceptionReason(error), phase, error);
            run.abort(failure, control);
            result = new VuResult(VuResult.Status.FAILED, failure, iterations, List.of(), null, counts.snapshot());
        } finally {
            String cancellation = control.enterCleanup(() -> run.workEnded(identity.vuId()));
            if (!fatal && cancellation != null) {
                result = cancelledResult(result, cancellation, phase, counts);
            }

            closeUser(scope, result, cleanup, resources);
        }

        var cleanupFailures = cleanup.all();
        var status = result.status() == VuResult.Status.COMPLETED && !cleanupFailures.isEmpty()
                ? VuResult.Status.FAILED
                : result.status();
        return new VuResult(status, cleanup.primary(result.failure()), result.iterations(), cleanupFailures,
                result.detail(), result.iterationCounts());
    }

    private LifecycleScope<UserContext, VuResult> prepareUser(ResourceScope resources) throws Exception {
        var bindings = run.poolBindings();
        var pools = bindings == null
                ? run.pools()
                : bindings.prepareUser(identity.scenarioId(), identity.vuId(), run.pools(), resources);

        var shared = run.sharedState();
        var state = shared == null
                ? ScopedState.EMPTY
                : shared.prepareUser(identity.scenarioId(), identity.vuId(), resources);

        user = new UserContext(identity.runId(), identity.scenarioId(), identity.vuId(), resources::register,
                control::remainingBudget, run.prepareClients(control, resources), pools,
                resources.register(new ExclusivePool.Owner())::acquire, state);
        return new LifecycleScope<>(user, hooks, resources);
    }

    private static VuResult cancelledResult(VuResult result, String cancellation, Failure.Phase phase,
            ResultCounter counts) {
        var previous = result.failure();
        var cause = previous == null ? null : previous.cause();
        var cancelled = previous != null && previous.reason().equals(cancellation)
                ? previous
                : new Failure(cancellation, previous == null ? phase : previous.phase(), cause, previous);
        return new VuResult(VuResult.Status.CANCELLED, cancelled, result.iterations(), List.of(), null,
                counts.snapshot());
    }

    private void closeUser(LifecycleScope<UserContext, VuResult> scope, VuResult result, CleanupFailures cleanup,
            ResourceScope resources) {
        boolean interrupted = Thread.interrupted();
        try {
            java.util.function.Consumer<Error> onFatal = error -> run.abort(new Failure(
                    ActionExecutor.exceptionReason(error), cleanup.all().getLast().phase(), error), control);
            if (scope == null) {
                resources.closeWith(cleanup.resourceObserver(onFatal));
            } else {
                scope.close(result, cleanup, onFatal);
                user.vars().local().clear();
            }
        } finally {
            if (interrupted || cleanup.interrupted()) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private VuResult executeIterations(List<IterationResult> iterations, ResultCounter counts) {
        var history = run.history();

        while (run.admit(() -> {
            boolean admitted = !control.retiring() && control.currentCancellation() == null
                    && counts.total() < policy.maxIterations() && (window == null || window.contains(clock.now()));
            if (admitted) {
                run.iterationStarted(user.scenarioId());
            }
            return admitted;
        })) {
            var iteration = executor.execute(scenario, user).numbered(counts.total() + 1);
            counts.record(iteration);
            run.recordIteration(user.scenarioId(), iteration, dueAt);
            if (iterations.size() < history.iterationSamplesPerUser()) {
                iterations.add(history.retainPayloads() ? iteration : iteration.summary());
            }

            if (iteration.status() == IterationResult.Status.CANCELLED) {
                return new VuResult(VuResult.Status.CANCELLED, iteration.failure(), iterations, List.of(), null,
                        counts.snapshot());
            }
            if (iteration.buildFailed()) {
                return new VuResult(VuResult.Status.FAILED, iteration.failure(), iterations, List.of(), null,
                        counts.snapshot());
            }
        }
        return counts.total() == 0 && run.stopped()
                ? stoppedBeforeFirstIteration()
                : new VuResult(VuResult.Status.COMPLETED, null, iterations, List.of(), null, counts.snapshot());
    }

    private static VuResult stoppedBeforeFirstIteration() {
        return new VuResult(VuResult.Status.COMPLETED, null, List.of(), List.of(), "STOPPED_BEFORE_FIRST_ITERATION");
    }
}
