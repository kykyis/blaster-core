package io.blaster.core;

import java.util.Objects;

final class VuControl {
    final Object lock;
    private String cancellation;

    VuControl(Object lock) {
        this.lock = lock;
    }

    String cancellation() {
        synchronized (lock) {
            return cancellation;
        }
    }

    void cancel(String reason) {
        synchronized (lock) {
            if (cancellation == null) {
                cancellation = Objects.requireNonNull(reason, "reason");
            }
        }
    }

    String currentCancellation() {
        synchronized (lock) {
            if (Thread.currentThread().isInterrupted()) {
                cancel("INTERRUPTED");
            }
            return cancellation();
        }
    }
}
