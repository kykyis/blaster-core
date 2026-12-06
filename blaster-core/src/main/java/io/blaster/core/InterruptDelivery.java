package io.blaster.core;

import java.util.concurrent.CompletableFuture;

final class InterruptDelivery {
    private final Thread target;
    private final CompletableFuture<Void> delivered = new CompletableFuture<>();

    InterruptDelivery(Thread target) {
        this.target = target;
    }

    void deliver() {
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
