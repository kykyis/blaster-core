package io.blaster.core.internal.execution;

import java.util.Objects;

import io.blaster.api.Scenario;
import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.api.action.Chain;
import io.blaster.api.action.Iteration;
import io.blaster.api.context.UserContext;
import io.blaster.api.failure.Failure;
import io.blaster.core.run.result.IterationResult;
import io.blaster.core.run.result.IterationResult.Status;

import static io.blaster.api.failure.Failure.Phase.BUILD_ITERATION;
import static io.blaster.api.failure.Failure.Phase.BUILD_NEXT_ACTION;

public final class IterationExecutor {
    private final ActionExecutor actions;

    public IterationExecutor(ActionExecutor actions) {
        this.actions = actions;
    }

    public IterationResult execute(Scenario scenario, UserContext user) {
        Failure cancellation = actions.currentCancellation(BUILD_ITERATION, null);
        if (cancellation != null) {
            return cancelled(cancellation);
        }
        Iteration iteration;
        try {
            iteration = scenario.iteration(user);
        } catch (InterruptedException exception) {
            return cancelled(actions.interrupted(BUILD_ITERATION, exception));
        } catch (Exception | AssertionError exception) {
            return buildFailure(BUILD_ITERATION, exception);
        }

        cancellation = actions.currentCancellation(BUILD_ITERATION, null);
        if (cancellation != null) {
            return cancelled(cancellation);
        }
        if (iteration == null) {
            return buildFailure(new Failure("INVALID_ITERATION", BUILD_ITERATION, null));
        }
        return switch (iteration) {
            case Action<?> action -> iterationResult(actions.execute(action, user));
            case Chain<?> chain -> executeChain(chain, user);
        };
    }

    private IterationResult executeChain(Chain<?> chain, UserContext user) {
        ActionOutcome<?> outcome = null;
        Failure firstFailure = null;

        for (var step : chain.steps()) {
            var cancellation = actions.currentCancellation(BUILD_NEXT_ACTION, null);
            if (cancellation != null) {
                return cancelled(cancellation);
            }

            if (step.requiresInput() && (outcome == null || !outcome.hasValue())) {
                if (outcome != null && outcome.failure() == null) {
                    var failure = new Failure("REQUIRED_INPUT_MISSING", BUILD_NEXT_ACTION, null);
                    if (!chain.continuesOnFailure()) {
                        return completed(failure);
                    }
                    if (firstFailure == null) {
                        firstFailure = failure;
                    }
                }
                outcome = null;
                continue;
            }

            Action<?> action;
            try {
                action = Objects.requireNonNull(step.build(outcome), "Next action factory returned null");
            } catch (InterruptedException exception) {
                return cancelled(actions.interrupted(BUILD_NEXT_ACTION, exception));
            } catch (Exception | AssertionError exception) {
                var failure = buildFailure(BUILD_NEXT_ACTION, exception);
                return firstFailure == null || !failure.buildFailed() ? failure : buildFailure(firstFailure);
            }

            outcome = actions.execute(action, user);
            if (outcome.failure() != null) {
                var failure = iterationResult(outcome);
                if (failure.status() == Status.CANCELLED) {
                    return failure;
                }
                if (step.optional()) {
                    continue;
                }
                if (!chain.continuesOnFailure()) {
                    return failure;
                }
                if (firstFailure == null) {
                    firstFailure = failure.failure();
                }
            }
        }
        return completed(firstFailure);
    }

    private IterationResult iterationResult(ActionOutcome<?> outcome) {
        var failure = outcome.failure();
        var cancellation = actions.currentCancellation(failure == null ? Failure.Phase.BODY : failure.phase(), failure);
        if (cancellation != null) {
            return cancelled(failure != null && failure.reason().equals(cancellation.reason())
                    ? failure
                    : cancellation);
        }
        return completed(failure);
    }

    private static IterationResult completed(Failure failure) {
        return new IterationResult(failure == null ? Status.SUCCESS : Status.FAILED, failure, false, 0);
    }

    private IterationResult buildFailure(Failure.Phase phase, Throwable exception) {
        var cancellation = actions.currentCancellation(phase, null);
        return cancellation == null
                ? buildFailure(new Failure(ActionExecutor.exceptionReason(exception), phase, exception))
                : cancelled(cancellation);
    }

    private static IterationResult cancelled(Failure failure) {
        return new IterationResult(Status.CANCELLED, failure, false, 0);
    }

    private static IterationResult buildFailure(Failure failure) {
        return new IterationResult(Status.FAILED, failure, true, 0);
    }
}
