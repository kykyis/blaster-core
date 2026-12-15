package io.blaster.core.internal.lifecycle;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/** Keeps lifecycle work off the submitting thread when the virtual thread scheduler rejects it. */
public final class RejectedSubmission {
    private RejectedSubmission() {
    }

    public static void start(Runnable task, RejectedExecutionException rejection) {
        try {
            Thread.ofPlatform().daemon().name("blaster-lifecycle-fallback").start(task);
        } catch (RuntimeException | Error failure) {
            if (failure != rejection) {
                rejection.addSuppressed(failure);
            }
            throw rejection;
        }
    }

    public static Executor withFallback(Executor primary) {
        return task -> {
            try {
                primary.execute(task);
            } catch (RejectedExecutionException rejection) {
                start(task, rejection);
            }
        };
    }
}
