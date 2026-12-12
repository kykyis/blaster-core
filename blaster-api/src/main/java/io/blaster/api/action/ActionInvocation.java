package io.blaster.api.action;

import java.util.Objects;

import io.blaster.api.failure.Failure;

/** Per-invocation access to the runner's cancellation boundary. */
public final class ActionInvocation {
    @FunctionalInterface
    public interface Cancellation {
        Failure check(Failure.Phase phase, InterruptedException interruption);
    }

    private final Cancellation cancellation;
    private final Runnable attempt;
    private Object failureDetail;

    public ActionInvocation(Cancellation cancellation) {
        this(cancellation, () -> {
        });
    }

    public ActionInvocation(Cancellation cancellation, Runnable attempt) {
        this.cancellation = Objects.requireNonNull(cancellation, "cancellation");
        this.attempt = Objects.requireNonNull(attempt, "attempt");
    }

    /** Returns the signal for a protocol adapter to record an admitted transmission. */
    public Runnable attempt() {
        return attempt;
    }

    static ActionInvocation standalone() {
        return new ActionInvocation((phase, interruption) -> Thread.currentThread().isInterrupted()
                ? new Failure("INTERRUPTED", phase, interruption)
                : null);
    }

    /** Sets diagnostic context for failures from checks attached to the returned action. */
    public void failureDetail(Object detail) {
        this.failureDetail = detail;
    }

    public Failure withFailureDetail(Failure failure) {
        return failureDetail == null || failure.detail() != null ? failure : failure.withDetail(failureDetail);
    }

    public Failure cancellation(Failure.Phase phase, Failure.CheckDiagnostic check, InterruptedException interruption) {
        if (interruption != null) {
            Thread.currentThread().interrupt();
        }

        Failure failure = cancellation.check(phase, interruption);
        return failure == null || check == null ? failure : failure.withCheck(check);
    }
}
