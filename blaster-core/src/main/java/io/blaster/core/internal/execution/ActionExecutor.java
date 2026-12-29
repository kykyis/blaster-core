package io.blaster.core.internal.execution;

import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionInvocation;
import io.blaster.api.action.ActionOutcome;
import io.blaster.api.action.FailureDraft;
import io.blaster.api.context.UserContext;
import io.blaster.api.failure.ActionFailureException;
import io.blaster.api.failure.Failure;
import io.blaster.api.failure.Failure.CheckDiagnostic;
import io.blaster.core.internal.execution.ActionObserver.Measurement;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.result.ActionResult;

import static io.blaster.api.failure.Failure.Phase.BODY;
import static io.blaster.api.failure.Failure.Phase.CHECK;
import static io.blaster.api.failure.Failure.Phase.ON_FAILURE;

public final class ActionExecutor {
    private final NanoClock clock;
    private final Object lock;
    private final Supplier<String> cancellationReason;
    private final BiConsumer<Measurement, ActionResult<?>> results;
    private final ActionObserver observer;

    public ActionExecutor(NanoClock clock, Supplier<String> cancellationReason, Consumer<ActionResult<?>> results) {
        this(clock, new Object(), cancellationReason, results, ActionObserver.NONE);
    }

    public ActionExecutor(NanoClock clock, Object lock, Supplier<String> cancellationReason,
            Consumer<ActionResult<?>> results, ActionObserver observer) {
        this(clock, lock, cancellationReason, observer, (measurement, result) -> {
            measurement.finish(result);
            results.accept(result);
        });
        Objects.requireNonNull(results, "results");
    }

    public ActionExecutor(NanoClock clock, Object lock, Supplier<String> cancellationReason,
            ActionObserver observer, BiConsumer<Measurement, ActionResult<?>> results) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.lock = lock;
        this.cancellationReason = Objects.requireNonNull(cancellationReason, "cancellationReason");
        this.results = Objects.requireNonNull(results, "results");
        this.observer = Objects.requireNonNull(observer, "observer");
    }

    public <T> ActionOutcome<T> execute(Action<T> action, UserContext user) {
        long start;
        Measurement measurement;
        synchronized (lock) {
            Failure cancellation = cancellation(BODY, null, null);
            if (cancellation != null) {
                return ActionOutcome.failed(cancellation);
            }
            start = clock.now();
            measurement = action.measurementKind() == null
                    ? Measurement.NONE
                    : observer.start(action.measurementKind(), action.name());
        }

        var invocation = new ActionInvocation((phase, interruption) -> {
            synchronized (lock) {
                return cancellation(phase, interruption, null);
            }
        }, measurement::attempt);
        var outcome = evaluateBody(action, user, invocation, start, measurement);

        var preliminaryFailure = outcome.failure();
        Checked<T> checked = new Checked<>(outcome, preliminaryFailure == null ? BODY : preliminaryFailure.phase(),
                preliminaryFailure == null ? null : preliminaryFailure.check());
        if (outcome.hasValue() && !action.checks().isEmpty()) {
            checked = evaluateChecks(action, outcome, start, invocation, measurement);
            outcome = checked.outcome();
            if (outcome.failure() != null) {
                outcome = ActionOutcome.failed(invocation.withFailureDetail(outcome.failure()));
            }
        }

        long duration = NanoClock.elapsed(start, clock.now());
        Failure original = outcome.failure();
        synchronized (lock) {
            Failure cancellation = cancellation(checked.phase(), interruptionOf(original), null);
            if (cancellation != null && checked.diagnostic() != null) {
                cancellation = cancellation.withCheck(checked.diagnostic());
            }
            if (cancellation != null || original == null || action.failureHandler() == null) {
                return record(measurement, action.name(), duration, cancellation, outcome);
            }
        }

        outcome = handleFailure(action, original, duration, measurement);
        synchronized (lock) {
            var cancellation = cancellation(ON_FAILURE, interruptionOf(outcome.failure()), original);
            return record(measurement, action.name(), duration, cancellation, outcome);
        }
    }

    private <T> ActionOutcome<T> evaluateBody(Action<T> action, UserContext user, ActionInvocation invocation,
            long start, Measurement measurement) {
        ActionOutcome<T> outcome;
        try {
            outcome = action.evaluate(user, invocation);
        } catch (InterruptedException exception) {
            outcome = ActionOutcome.failed(interrupted(BODY, exception));
        } catch (ActionFailureException exception) {
            outcome = ActionOutcome.failed(new Failure(exception.reason(), BODY, exception));
        } catch (Exception | AssertionError exception) {
            outcome = ActionOutcome.failed(new Failure(exceptionReason(exception), BODY, exception));
        } catch (Error error) {
            recordFatal(measurement, action.name(), NanoClock.elapsed(start, clock.now()), BODY, error, null);
            throw error;
        }

        return outcome;
    }

    private <T> Checked<T> evaluateChecks(Action<T> action, ActionOutcome<T> outcome, long start,
            ActionInvocation invocation, Measurement measurement) {
        var checked = new Checked<>(outcome, BODY, null);
        for (var named : action.checks()) {
            var cancellation = invocation.cancellation(checked.phase(), checked.diagnostic(), null);
            if (cancellation != null) {
                return new Checked<>(ActionOutcome.failed(cancellation), checked.phase(), checked.diagnostic());
            }

            var diagnostic = new CheckDiagnostic(named.name(), null);
            try {
                var result = named.check().evaluate(outcome.value());
                if (result == null) {
                    return checkFailure("INVALID_CHECK_RESULT", null, diagnostic);
                }
                if (!result.passed()) {
                    return checkFailure("CHECK_FAILED", null, new CheckDiagnostic(named.name(), result.detail()));
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return checkFailure("INTERRUPTED", exception, diagnostic);
            } catch (Exception | AssertionError exception) {
                return checkFailure(exceptionReason(exception), exception, diagnostic);
            } catch (Error error) {
                recordFatal(measurement, action.name(), NanoClock.elapsed(start, clock.now()), CHECK, error,
                        diagnostic);
                throw error;
            }

            checked = new Checked<>(outcome, CHECK, diagnostic);
        }
        return checked;
    }

    private <T> Checked<T> checkFailure(String reason, Throwable cause, CheckDiagnostic diagnostic) {
        var outcome = ActionOutcome.<T>failed(new Failure(reason, CHECK, cause).withCheck(diagnostic));
        return new Checked<>(outcome, CHECK, diagnostic);
    }

    private record Checked<T>(ActionOutcome<T> outcome, Failure.Phase phase, CheckDiagnostic diagnostic) {
    }

    private <T> ActionOutcome<T> handleFailure(Action<T> action, Failure original, long duration,
            Measurement measurement) {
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
            recordFatal(measurement, action.name(), duration, ON_FAILURE, error, null);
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

    public static String exceptionReason(Throwable exception) {
        String name = exception.getClass().getSimpleName();
        return name.isEmpty() ? exception.getClass().getName() : name;
    }

    private static InterruptedException interruptionOf(Failure failure) {
        return failure != null && failure.cause() instanceof InterruptedException exception ? exception : null;
    }

    private <T> ActionOutcome<T> record(Measurement measurement, String name, long duration, Failure cancellation,
            ActionOutcome<T> outcome) {
        var chosen = cancellation == null ? outcome : ActionOutcome.<T>failed(cancellation);
        results.accept(measurement, new ActionResult<>(name, chosen, duration, cancellation != null, null));
        return chosen;
    }

    private void recordFatal(Measurement measurement, String name, long duration, Failure.Phase phase, Error error,
            CheckDiagnostic diagnostic) {
        synchronized (lock) {
            try {
                var failure = new Failure(exceptionReason(error), phase, error).withCheck(diagnostic);
                record(measurement, name, duration, null, ActionOutcome.failed(failure));
            } catch (RuntimeException | Error reportingFailure) {
                if (reportingFailure != error) {
                    error.addSuppressed(reportingFailure);
                }
            }
        }
    }
}
