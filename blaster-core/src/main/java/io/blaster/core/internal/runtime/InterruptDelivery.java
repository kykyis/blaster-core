package io.blaster.core.internal.runtime;

import java.util.concurrent.CompletableFuture;

public final class InterruptDelivery {
    private final Thread target;
    private final CompletableFuture<Void> delivered = new CompletableFuture<>();

    InterruptDelivery(Thread target) {
        this.target = target;
    }

    public void deliver() {
        try {
            target.interrupt();
        } finally {
            delivered.complete(null);
        }
    }

    void await() {
        delivered.join();
    }
}
