package io.blaster.http.transport;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/** Counts admitted writes and signals the engine's per-action measurement. */
public final class AttemptCounter {
    private final AtomicLong count = new AtomicLong();

    private final Runnable admittedWrite;

    public AttemptCounter() {
        this(() -> {
        });
    }

    public AttemptCounter(Runnable admittedWrite) {
        this.admittedWrite = Objects.requireNonNull(admittedWrite, "admittedWrite");
    }

    public void record() {
        count.incrementAndGet();
        admittedWrite.run();
    }

    public long count() {
        return count.get();
    }
}
