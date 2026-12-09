package io.blaster.core.internal.lifecycle;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import io.blaster.api.failure.Failure;
import io.blaster.core.internal.execution.ActionExecutor;

public final class CleanupFailures {
    private boolean interrupted;
    private final List<Failure> failures = new ArrayList<>();

    void add(Failure.Phase phase, Throwable cause) {
        interrupted |= cause instanceof InterruptedException;
        failures.add(new Failure(ActionExecutor.exceptionReason(cause), phase, cause));
    }

    public void captureInterrupt() {
        interrupted |= Thread.interrupted();
    }

    public void closeResource(AutoCloseable resource, Consumer<Error> onFatal) {
        try {
            resource.close();
        } catch (Throwable failure) {
            add(Failure.Phase.RESOURCE_CLOSE, failure);
            reportFatal(Failure.Phase.RESOURCE_CLOSE, failure, onFatal);
        } finally {
            captureInterrupt();
        }
    }

    void reportFatal(Failure.Phase phase, Throwable failure, Consumer<Error> onFatal) {
        if (failure instanceof Error error && !(error instanceof AssertionError)) {
            try {
                onFatal.accept(error);
            } catch (Throwable reportingFailure) {
                if (reportingFailure != failure) {
                    add(phase, reportingFailure);
                }
            }
        }
    }

    public void append(CleanupFailures other) {
        failures.addAll(other.failures);
        interrupted |= other.interrupted;
    }

    public boolean interrupted() {
        return interrupted;
    }

    public Failure primary(Failure workFailure) {
        return workFailure == null && !failures.isEmpty() ? failures.getFirst() : workFailure;
    }

    public List<Failure> all() {
        return List.copyOf(failures);
    }
}
