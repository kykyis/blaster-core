package io.blaster.core;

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

    VuWork(IterationExecutor executor, Scenario scenario, UserContext user) {
        this(executor, scenario, user, Lifecycle.none());
    }

    VuWork(IterationExecutor executor, Scenario scenario, UserContext identity, Lifecycle<UserContext, VuResult> hooks) {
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
            scope.prepare();
            result = executeIterations();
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
        return VuResult.of(executor.execute(scenario, user));
    }
}
