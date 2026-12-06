package io.blaster.core;

import java.util.ArrayList;
import java.util.List;

import io.blaster.api.Failure;

final class CleanupFailures {
    private final List<Failure> failures = new ArrayList<>();

    void add(Failure.Phase phase, Throwable cause) {
        failures.add(new Failure(ActionExecutor.exceptionReason(cause), phase, cause));
    }

    Failure primary(Failure workFailure) {
        return workFailure == null && !failures.isEmpty() ? failures.getFirst() : workFailure;
    }

    List<Failure> all() {
        return List.copyOf(failures);
    }
}
