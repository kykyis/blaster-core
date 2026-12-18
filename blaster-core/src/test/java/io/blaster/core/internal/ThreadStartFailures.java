package io.blaster.core.internal;

import java.util.concurrent.RejectedExecutionException;

/** Fails two consecutive thread constructions on the calling thread only. */
public final class ThreadStartFailures extends InheritableThreadLocal<Boolean> implements AutoCloseable {
    public final RejectedExecutionException rejection = new RejectedExecutionException("Virtual thread rejected");
    public final IllegalStateException fallback = new IllegalStateException("Platform thread unavailable");
    private int remaining;
    private boolean rejected;

    public void arm(int successfulStarts) {
        remaining = successfulStarts;
        rejected = false;
        set(true);
    }

    @Override
    protected Boolean childValue(Boolean parent) {
        if (!Boolean.TRUE.equals(parent)) {
            return null;
        }
        if (remaining > 0) {
            remaining--;
            return null;
        }
        if (rejected) {
            remove();
            throw fallback;
        }
        rejected = true;
        throw rejection;
    }

    @Override
    public void close() {
        remove();
    }
}
