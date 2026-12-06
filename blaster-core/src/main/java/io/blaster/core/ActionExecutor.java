package io.blaster.core;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

import io.blaster.api.Action;
import io.blaster.api.ActionFailureException;
import io.blaster.api.ActionOutcome;
import io.blaster.api.Failure;
import io.blaster.api.FailureDraft;
import io.blaster.api.UserContext;

import static io.blaster.api.Failure.Phase.BODY;
import static io.blaster.api.Failure.Phase.ON_FAILURE;

final class ActionExecutor {
    private final NanoClock clock;
    private final Supplier<String> cancellationReason;
    private final Consumer<ActionResult<?>> results;

    ActionExecutor(NanoClock clock, Supplier<String> cancellationReason, Consumer<ActionResult<?>> results) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.cancellationReason = Objects.requireNonNull(cancellationReason, "cancellationReason");
        this.results = Objects.requireNonNull(results, "results");
    }

    <T> ActionOutcome<T> execute(Action<T> action, UserContext user) {
        long start = clock.now();
        ActionOutcome<T> outcome;
        InterruptedException interruption = null;
        try {
            outcome = ActionOutcome.success(action.body().run(user));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            interruption = exception;
            outcome = ActionOutcome.failed(new Failure("INTERRUPTED", BODY, exception));
        } catch (ActionFailureException exception) {
            outcome = ActionOutcome.failed(new Failure(exception.reason(), BODY, exception));
        } catch (Exception | AssertionError exception) {
            outcome = ActionOutcome.failed(new Failure(exceptionReason(exception), BODY, exception));
        } catch (Error error) {
            recordFatal(action.name(), NanoClock.elapsed(start, clock.now()), BODY, error);
            throw error;
        }
        long duration = NanoClock.elapsed(start, clock.now());
        Failure cancellation = cancellation(BODY, interruption, null);
        if (cancellation != null) {
            outcome = ActionOutcome.failed(cancellation);
        } else if (outcome.failure() != null && action.failureHandler() != null) {
            outcome = handleFailure(action, outcome.failure(), duration);
        }
        results.accept(new ActionResult<>(action.name(), outcome, duration));
        return outcome;
    }

    private <T> ActionOutcome<T> handleFailure(Action<T> action, Failure original, long duration) {
        var draft = new FailureDraft<T>(original);
        ActionOutcome<T> outcome;
        InterruptedException interruption = null;
        try {
            action.failureHandler().handle(original, draft);
            outcome = draft.outcome();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            interruption = exception;
            outcome = ActionOutcome.failed(new Failure("INTERRUPTED", ON_FAILURE, exception, original));
        } catch (Exception | AssertionError exception) {
            outcome = ActionOutcome.failed(new Failure(exceptionReason(exception), ON_FAILURE, exception, original));
        } catch (Error error) {
            recordFatal(action.name(), duration, ON_FAILURE, error);
            throw error;
        }
        Failure cancellation = cancellation(ON_FAILURE, interruption, original);
        return cancellation == null ? outcome : ActionOutcome.failed(cancellation);
    }

    Failure interrupted(Failure.Phase phase, InterruptedException exception) {
        Thread.currentThread().interrupt();
        return cancellation(phase, exception, null);
    }

    private Failure cancellation(Failure.Phase phase, InterruptedException interruption, Failure original) {
        String reason = cancellationReason.get();
        if (reason != null) {
            return new Failure(reason, phase, interruption, original);
        }
        if (interruption != null || Thread.currentThread().isInterrupted()) {
            return new Failure("INTERRUPTED", phase, interruption, original);
        }
        return null;
    }

    static String exceptionReason(Throwable exception) {
        String name = exception.getClass().getSimpleName();
        return name.isEmpty() ? exception.getClass().getName() : name;
    }

    private void recordFatal(String name, long duration, Failure.Phase phase, Error error) {
        try {
            var outcome = ActionOutcome.failed(new Failure(exceptionReason(error), phase, error));
            results.accept(new ActionResult<>(name, outcome, duration));
        } catch (RuntimeException | Error reportingFailure) {
            if (reportingFailure != error) {
                error.addSuppressed(reportingFailure);
            }
        }
    }
}
