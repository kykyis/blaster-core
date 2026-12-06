package io.blaster.core;

import java.util.Objects;

import io.blaster.api.Action;
import io.blaster.api.ActionOutcome;
import io.blaster.api.Chain;
import io.blaster.api.Failure;
import io.blaster.api.Iteration;
import io.blaster.api.Scenario;
import io.blaster.api.UserContext;

import static io.blaster.api.Failure.Phase.BUILD_ITERATION;
import static io.blaster.api.Failure.Phase.BUILD_NEXT_ACTION;

final class IterationExecutor {
    private final ActionExecutor actions;

    IterationExecutor(ActionExecutor actions) {
        this.actions = actions;
    }

    IterationResult execute(Scenario scenario, UserContext user) {
        Failure cancellation = actions.currentCancellation(BUILD_ITERATION, null);
        if (cancellation != null) {
            return IterationResult.cancelled(cancellation);
        }
        Iteration iteration;
        try {
            iteration = scenario.iteration(user);
        } catch (InterruptedException exception) {
            return IterationResult.cancelled(actions.interrupted(BUILD_ITERATION, exception));
        } catch (Exception | AssertionError exception) {
            return buildFailure(BUILD_ITERATION, exception);
        }

        cancellation = actions.currentCancellation(BUILD_ITERATION, null);
        if (cancellation != null) {
            return IterationResult.cancelled(cancellation);
        }
        if (iteration == null) {
            return IterationResult.buildFailure(new Failure("INVALID_ITERATION", BUILD_ITERATION, null));
        }
        return switch (iteration) {
            case Action<?> action -> iterationResult(actions.execute(action, user));
            case Chain<?> chain -> executeChain(chain, user);
        };
    }

    private IterationResult executeChain(Chain<?> chain, UserContext user) {
        ActionOutcome<?> outcome = null;
        for (var step : chain.steps()) {
            var cancellation = actions.currentCancellation(BUILD_NEXT_ACTION, null);
            if (cancellation != null) {
                return IterationResult.cancelled(cancellation);
            }
            if (step.requiresInput() && !outcome.hasValue()) {
                return new IterationResult(new Failure("REQUIRED_INPUT_MISSING", BUILD_NEXT_ACTION, null));
            }

            Action<?> action;
            try {
                action = Objects.requireNonNull(step.build(outcome), "Next action factory returned null");
            } catch (InterruptedException exception) {
                return IterationResult.cancelled(actions.interrupted(BUILD_NEXT_ACTION, exception));
            } catch (Exception | AssertionError exception) {
                return buildFailure(BUILD_NEXT_ACTION, exception);
            }
            outcome = actions.execute(action, user);
            if (outcome.failure() != null) {
                return iterationResult(outcome);
            }
        }
        return new IterationResult(null);
    }

    private IterationResult iterationResult(ActionOutcome<?> outcome) {
        var failure = outcome.failure();
        var cancellation = actions.currentCancellation(failure == null ? Failure.Phase.BODY : failure.phase(), failure);
        if (cancellation != null) {
            return IterationResult.cancelled(failure != null && failure.reason().equals(cancellation.reason())
                    ? failure : cancellation);
        }
        return new IterationResult(failure);
    }

    private IterationResult buildFailure(Failure.Phase phase, Throwable exception) {
        var cancellation = actions.currentCancellation(phase, null);
        return cancellation == null
                ? IterationResult.buildFailure(new Failure(ActionExecutor.exceptionReason(exception), phase, exception))
                : IterationResult.cancelled(cancellation);
    }
}
