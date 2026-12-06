package io.blaster.core;

import io.blaster.api.Action;
import io.blaster.api.Failure;
import io.blaster.api.Iteration;
import io.blaster.api.Scenario;
import io.blaster.api.UserContext;

import static io.blaster.api.Failure.Phase.BUILD_ITERATION;

final class IterationExecutor {
    private final ActionExecutor actions;

    IterationExecutor(ActionExecutor actions) {
        this.actions = actions;
    }

    IterationResult execute(Scenario scenario, UserContext user) {
        Iteration iteration;
        try {
            iteration = scenario.iteration(user);
        } catch (InterruptedException exception) {
            return new IterationResult(actions.interrupted(BUILD_ITERATION, exception));
        } catch (Exception | AssertionError exception) {
            return new IterationResult(new Failure(ActionExecutor.exceptionReason(exception), BUILD_ITERATION, exception));
        }

        if (iteration == null) {
            return new IterationResult(new Failure("INVALID_ITERATION", BUILD_ITERATION, null));
        }
        return new IterationResult(actions.execute((Action<?>) iteration, user).failure());
    }
}
