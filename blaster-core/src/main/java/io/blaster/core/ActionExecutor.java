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
    private final Object lock;
    private final Supplier<String> cancellationReason;
    private final Consumer<ActionResult<?>> results;

    ActionExecutor(NanoClock clock, Supplier<String> cancellationReason, Consumer<ActionResult<?>> results) {
        this(clock, new Object(), cancellationReason, results);
    }

    ActionExecutor(NanoClock clock, VuControl control, Consumer<ActionResult<?>> results) {
        this(clock, control.lock, control::currentCancellation, results);
    }

    private ActionExecutor(NanoClock clock, Object lock, Supplier<String> cancellationReason,
                           Consumer<ActionResult<?>> results) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.lock = lock;
        this.cancellationReason = Objects.requireNonNull(cancellationReason, "cancellationReason");
        this.results = Objects.requireNonNull(results, "results");
    }

    <T> ActionOutcome<T> execute(Action<T> action, UserContext user) {
        long start;
        synchronized (lock) {
            Failure cancellation = cancellation(BODY, null, null);
            if (cancellation != null) {
                return ActionOutcome.failed(cancellation);
            }
            start = clock.now();
        }

        ActionOutcome<T> outcome;
        try {
            outcome = ActionOutcome.success(action.body().run(user));
        } catch (InterruptedException exception) {
            outcome = ActionOutcome.failed(interrupted(BODY, exception));
        } catch (ActionFailureException exception) {
            outcome = ActionOutcome.failed(new Failure(exception.reason(), BODY, exception));
        } catch (Exception | AssertionError exception) {
            outcome = ActionOutcome.failed(new Failure(exceptionReason(exception), BODY, exception));
        } catch (Error error) {
            recordFatal(action.name(), NanoClock.elapsed(start, clock.now()), BODY, error);
            throw error;
        }

        long duration = NanoClock.elapsed(start, clock.now());
        Failure original = outcome.failure();
        synchronized (lock) {
            Failure cancellation = cancellation(BODY, interruptionOf(original), null);
            if (cancellation != null || original == null || action.failureHandler() == null) {
                return record(action.name(), duration, cancellation, outcome);
            }
        }

        outcome = handleFailure(action, original, duration);
        synchronized (lock) {
            var cancellation = cancellation(ON_FAILURE, interruptionOf(outcome.failure()), original);
            return record(action.name(), duration, cancellation, outcome);
        }
    }

    private <T> ActionOutcome<T> handleFailure(Action<T> action, Failure original, long duration) {
        var draft = new FailureDraft<T>(original);
        try {
            action.failureHandler().handle(original, draft);
            return draft.outcome();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return ActionOutcome.failed(new Failure("INTERRUPTED", ON_FAILURE, exception, original));
        } catch (Exception | AssertionError exception) {
            return ActionOutcome.failed(new Failure(exceptionReason(exception), ON_FAILURE, exception, original));
        } catch (Error error) {
            recordFatal(action.name(), duration, ON_FAILURE, error);
            throw error;
        }
    }

    Failure interrupted(Failure.Phase phase, InterruptedException exception) {
        Thread.currentThread().interrupt();
        return cancellation(phase, exception, null);
    }

    Failure currentCancellation(Failure.Phase phase, Failure failure) {
        synchronized (lock) {
            return cancellation(phase, interruptionOf(failure), null);
        }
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

    private static InterruptedException interruptionOf(Failure failure) {
        return failure != null && failure.cause() instanceof InterruptedException exception ? exception : null;
    }

    private <T> ActionOutcome<T> record(String name, long duration, Failure cancellation, ActionOutcome<T> outcome) {
        var chosen = cancellation == null ? outcome : ActionOutcome.<T>failed(cancellation);
        results.accept(new ActionResult<>(name, chosen, duration));
        return chosen;
    }

    private void recordFatal(String name, long duration, Failure.Phase phase, Error error) {
        synchronized (lock) {
            try {
                record(name, duration, null, ActionOutcome.failed(new Failure(exceptionReason(error), phase, error)));
            } catch (RuntimeException | Error reportingFailure) {
                if (reportingFailure != error) {
                    error.addSuppressed(reportingFailure);
                }
            }
        }
    }
}
