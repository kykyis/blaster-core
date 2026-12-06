package io.blaster.core;

import java.util.ArrayList;
import java.util.List;

import io.blaster.api.Failure;
import io.blaster.api.Scenario;
import io.blaster.api.UserContext;

import static io.blaster.api.Failure.Phase.SETUP;

final class VuWork {
    private final IterationExecutor executor;
    private final Scenario scenario;
    private final UserContext user;
    private final LifecycleScope<UserContext, VuResult> scope;
    private final IterationPolicy policy;
    private final NanoClock clock;
    private final long windowStart;
    private final RunControl run;

    VuWork(IterationExecutor executor, Scenario scenario, UserContext user) {
        this(executor, scenario, user, Lifecycle.none());
    }

    VuWork(IterationExecutor executor, Scenario scenario, UserContext identity, Lifecycle<UserContext, VuResult> hooks) {
        this(executor, scenario, identity, hooks, IterationPolicy.ONCE, NanoClock.system(), 0);
    }

    VuWork(IterationExecutor executor, Scenario scenario, UserContext identity, Lifecycle<UserContext, VuResult> hooks,
           IterationPolicy policy, NanoClock clock, long windowStart) {
        this(executor, scenario, identity, hooks, policy, clock, windowStart,
                new RunControl(identity.runId(), 1));
    }

    VuWork(IterationExecutor executor, Scenario scenario, UserContext identity, Lifecycle<UserContext, VuResult> hooks,
           IterationPolicy policy, NanoClock clock, long windowStart, RunControl run) {
        this.run = run;
        this.policy = policy;
        this.clock = clock;
        this.windowStart = windowStart;
        this.executor = executor;
        this.scenario = scenario;
        var resources = new ResourceScope();
        this.user = new UserContext(identity.runId(), identity.scenarioId(), identity.vuId(), resources::register);
        this.scope = new LifecycleScope<>(user, hooks, resources);
    }

    VuResult run() {
        VuResult result = null;
        Error fatal = null;
        var cleanup = new CleanupFailures();
        try {
            if (run.admit()) {
                scope.prepare();
                result = executeIterations();
            } else {
                result = stoppedBeforeFirstIteration();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            result = new VuResult(VuResult.Status.CANCELLED, new Failure("INTERRUPTED", SETUP, exception), List.of());
        } catch (Exception | AssertionError failure) {
            result = new VuResult(VuResult.Status.FAILED,
                    new Failure(ActionExecutor.exceptionReason(failure), SETUP, failure), List.of());
        } catch (Error error) {
            fatal = error;
            result = new VuResult(VuResult.Status.FAILED,
                    new Failure(ActionExecutor.exceptionReason(error), SETUP, error), List.of());
        } finally {
            scope.close(result, cleanup, error -> {});
            user.vars().local().clear();
        }
        if (fatal != null) {
            for (var failure : cleanup.all()) {
                if (failure.cause() != fatal) {
                    fatal.addSuppressed(failure.cause());
                }
            }
            throw fatal;
        }
        return result.afterCleanup(cleanup);
    }

    private VuResult executeIterations() {
        var iterations = new ArrayList<IterationResult>();
        while (run.admit(() -> policy.admits(iterations.size(), clock, windowStart))) {
            var iteration = executor.execute(scenario, user);
            iterations.add(iteration);
            if (iteration.status() == IterationResult.Status.CANCELLED) {
                return new VuResult(VuResult.Status.CANCELLED, iteration.failure(), iterations);
            }
            if (iteration.buildFailed()) {
                return new VuResult(VuResult.Status.FAILED, iteration.failure(), iterations);
            }
        }
        return iterations.isEmpty() && run.stopped() ? stoppedBeforeFirstIteration()
                : new VuResult(VuResult.Status.COMPLETED, null, iterations);
    }

    private static VuResult stoppedBeforeFirstIteration() {
        return new VuResult(VuResult.Status.COMPLETED, null, List.of(), List.of(), "STOPPED_BEFORE_FIRST_ITERATION");
    }
}
