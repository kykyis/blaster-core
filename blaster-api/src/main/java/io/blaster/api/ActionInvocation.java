package io.blaster.api;

import java.util.Objects;

/** Per-invocation access to the runner's cancellation boundary. */
public final class ActionInvocation {
    @FunctionalInterface
    public interface Cancellation {
        Failure check(Failure.Phase phase, InterruptedException interruption);
    }

    private final Cancellation cancellation;

    public ActionInvocation(Cancellation cancellation) {
        this.cancellation = Objects.requireNonNull(cancellation, "cancellation");
    }

    static ActionInvocation standalone() {
        return new ActionInvocation((phase, interruption) -> Thread.currentThread().isInterrupted()
                ? new Failure("INTERRUPTED", phase, interruption) : null);
    }

    public Failure cancellation(Failure.Phase phase, Failure.CheckDiagnostic check, InterruptedException interruption) {
        if (interruption != null) {
            Thread.currentThread().interrupt();
        }
        Failure failure = cancellation.check(phase, interruption);
        return failure == null || check == null ? failure : failure.withCheck(check);
    }
}
