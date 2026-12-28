package io.blaster.core.internal.runtime;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import io.blaster.core.internal.lifecycle.RejectedSubmission;

public final class InterruptDelivery {
    private final Thread target;
    private final Runnable wakeup;
    private final CompletableFuture<Throwable> delivered = new CompletableFuture<>();

    InterruptDelivery(Thread target) {
        this(target, null);
    }

    InterruptDelivery(Thread target, Runnable wakeup) {
        this.target = target;
        this.wakeup = wakeup;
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
            signalOwner();
            delivered.complete(null);
        } catch (RuntimeException failure) {
            delivered.complete(failure);
        } catch (Error failure) {
            delivered.complete(failure);
            throw failure;
        }
    }

    private void signalOwner() {
        try {
            target.interrupt();
        } catch (RuntimeException | Error failure) {
            if (wakeup != null) {
                try {
                    wakeup.run();
                } catch (RuntimeException | Error secondary) {
                    if (failure != secondary) {
                        failure.addSuppressed(secondary);
                    }
                }
            }
            throw failure;
        }

        if (wakeup != null) {
            wakeup.run();
        }
    }

    Throwable await() {
        return delivered.join();
    }
}
