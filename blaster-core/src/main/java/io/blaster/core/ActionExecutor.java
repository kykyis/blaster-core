package io.blaster.core;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

import io.blaster.api.Action;
import io.blaster.api.ActionFailureException;
import io.blaster.api.ActionOutcome;
import io.blaster.api.Failure;
import io.blaster.api.UserContext;

import static io.blaster.api.Failure.Phase.BODY;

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
        try {
            outcome = ActionOutcome.success(action.body().run(user));
        } catch (InterruptedException exception) {
            outcome = ActionOutcome.failed(interrupted(BODY, exception));
        } catch (ActionFailureException exception) {
            outcome = ActionOutcome.failed(new Failure(exception.reason(), BODY, exception));
        } catch (Exception | AssertionError exception) {
            outcome = ActionOutcome.failed(new Failure(exceptionReason(exception), BODY, exception));
        } catch (Error error) {
            recordFatal(action.name(), start, BODY, error);
            throw error;
        }
        results.accept(new ActionResult<>(action.name(), outcome, NanoClock.elapsed(start, clock.now())));
        return outcome;
    }

    Failure interrupted(Failure.Phase phase, InterruptedException exception) {
        Thread.currentThread().interrupt();
        String reason = cancellationReason.get();
        return new Failure(reason == null ? "INTERRUPTED" : reason, phase, exception);
    }

    static String exceptionReason(Throwable exception) {
        String name = exception.getClass().getSimpleName();
        return name.isEmpty() ? exception.getClass().getName() : name;
    }

    private void recordFatal(String name, long start, Failure.Phase phase, Error error) {
        try {
            var outcome = ActionOutcome.failed(new Failure(exceptionReason(error), phase, error));
            results.accept(new ActionResult<>(name, outcome, NanoClock.elapsed(start, clock.now())));
        } catch (RuntimeException | Error reportingFailure) {
            if (reportingFailure != error) {
                error.addSuppressed(reportingFailure);
            }
        }
    }
}
