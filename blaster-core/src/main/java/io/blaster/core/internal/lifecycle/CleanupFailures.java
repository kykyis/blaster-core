package io.blaster.core.internal.lifecycle;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import io.blaster.api.failure.Failure;

public final class CleanupFailures {
    private final Consumer<Failure> onFailure;
    private final List<Failure> failures = new ArrayList<>();
    private boolean interrupted;

    public CleanupFailures() {
        this(failure -> {
        });
    }

    /** Reports each failure when it is registered by its owner. */
    public CleanupFailures(Consumer<Failure> onFailure) {
        this.onFailure = onFailure;
    }

    void add(Failure.Phase phase, Throwable cause) {
        interrupted |= cause instanceof InterruptedException;
        var name = cause.getClass().getSimpleName();
        var reason = name.isEmpty() ? cause.getClass().getName() : name;

        var failure = new Failure(reason, phase, cause);
        onFailure.accept(failure);
        failures.add(failure);
    }

    public void captureInterrupt() {
        interrupted |= Thread.interrupted();
    }

    public BiConsumer<AutoCloseable, Throwable> resourceObserver(Consumer<Error> onFatal) {
        return (resource, failure) -> recordClose(failure, onFatal);
    }

    public void closeResource(AutoCloseable resource, Consumer<Error> onFatal) {
        try {
            resource.close();
        } catch (Throwable failure) {
            recordClose(failure, onFatal);
            return;
        }
        captureInterrupt();
    }

    private void recordClose(Throwable failure, Consumer<Error> onFatal) {
        try {
            if (failure != null) {
                add(Failure.Phase.RESOURCE_CLOSE, failure);
                reportFatal(Failure.Phase.RESOURCE_CLOSE, failure, onFatal);
            }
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
