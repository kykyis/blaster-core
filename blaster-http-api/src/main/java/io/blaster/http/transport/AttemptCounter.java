package io.blaster.http.transport;

import java.util.concurrent.atomic.AtomicLong;

/** Counts admitted writes without invoking scenario or observer code. */
public final class AttemptCounter {
    private final AtomicLong count = new AtomicLong();

    public void record() {
        count.incrementAndGet();
    }

    public long count() {
        return count.get();
    }
}
