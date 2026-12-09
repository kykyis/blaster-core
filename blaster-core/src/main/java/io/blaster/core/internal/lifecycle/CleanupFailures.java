package io.blaster.core.internal.lifecycle;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import io.blaster.api.failure.Failure;
import io.blaster.core.internal.execution.ActionExecutor;

public final class CleanupFailures {
    private record Recorded(long order, Failure failure) {}

    private final AtomicLong sequence;
    private final List<Recorded> failures = new ArrayList<>();
    private boolean interrupted;

    public CleanupFailures() {
        this(new AtomicLong());
    }

    private CleanupFailures(AtomicLong sequence) {
        this.sequence = sequence;
    }

    /** Collects a scope's diagnostics with the same registration order as the run. */
    public CleanupFailures child() {
        return new CleanupFailures(sequence);
    }

    void add(Failure.Phase phase, Throwable cause) {
        interrupted |= cause instanceof InterruptedException;
        var failure = new Failure(ActionExecutor.exceptionReason(cause), phase, cause);
        failures.add(new Recorded(sequence.getAndIncrement(), failure));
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
        failures.sort(Comparator.comparingLong(Recorded::order));
        interrupted |= other.interrupted;
    }

    public boolean interrupted() {
        return interrupted;
    }

    public Failure primary(Failure workFailure) {
        return workFailure == null && !failures.isEmpty() ? failures.getFirst().failure() : workFailure;
    }

    public List<Failure> all() {
        return failures.stream().map(Recorded::failure).toList();
    }
}
