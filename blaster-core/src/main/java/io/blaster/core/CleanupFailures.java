package io.blaster.core;

import java.util.ArrayList;
import java.util.List;

import io.blaster.api.Failure;
import io.blaster.core.internal.execution.ActionExecutor;

final class CleanupFailures {
    private boolean interrupted;
    private final List<Failure> failures = new ArrayList<>();

    void add(Failure.Phase phase, Throwable cause) {
        interrupted |= cause instanceof InterruptedException;
        failures.add(new Failure(ActionExecutor.exceptionReason(cause), phase, cause));
    }

    void captureInterrupt() {
        interrupted |= Thread.interrupted();
    }

    boolean interrupted() {
        return interrupted;
    }

    Failure primary(Failure workFailure) {
        return workFailure == null && !failures.isEmpty() ? failures.getFirst() : workFailure;
    }

    List<Failure> all() {
        return List.copyOf(failures);
    }
}
