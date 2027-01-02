package io.blaster.codec.registry;

import java.time.Duration;

import io.blaster.codec.registry.RegistryException.Reason;

final class LookupBudget {
    private final long started = System.nanoTime();
    private final long nanos;

    LookupBudget(Duration remaining) {
        if (remaining == null) {
            throw new RegistryException(Reason.CONFIGURATION);
        }

        nanos = remaining.isPositive() ? java.util.concurrent.TimeUnit.NANOSECONDS.convert(remaining) : 0;
    }

    long remaining() {
        if (Thread.currentThread().isInterrupted()) {
            throw new RegistryException(Reason.CANCELLED);
        }

        long left = nanos - (System.nanoTime() - started);
        if (left <= 0) {
            throw new RegistryException(Reason.TIMEOUT);
        }

        return left;
    }
}
