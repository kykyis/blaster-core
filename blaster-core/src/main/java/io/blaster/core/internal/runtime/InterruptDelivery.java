package io.blaster.core.internal.runtime;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import io.blaster.core.internal.lifecycle.RejectedSubmission;

public final class InterruptDelivery {
    private final Thread target;
    private final CompletableFuture<Throwable> delivered = new CompletableFuture<>();

    InterruptDelivery(Thread target) {
        this.target = target;
    }

    void submit(Executor primary) {
        try {
            RejectedSubmission.withFallback(primary).execute(this::deliver);
        } catch (RuntimeException | Error failure) {
            // Neither helper started. There can be no late interrupt during teardown.
            delivered.complete(failure);
        }
    }

    public void deliver() {
        try {
            target.interrupt();
        } finally {
            delivered.complete(null);
        }
    }

    Throwable await() {
        return delivered.join();
    }
}
