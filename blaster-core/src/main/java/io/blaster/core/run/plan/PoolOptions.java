package io.blaster.core.run.plan;

import java.time.Duration;
import java.util.Objects;

/** Delivery policy and per-instance snapshot budgets for a resolved pool. */
public record PoolOptions(Strategy strategy, int maxRows, long maxBytes, Long seed, String uniqueKey, boolean reuse, Wait waitPolicy, Duration leaseDuration, Prefetch prefetch) {
    public enum Strategy { SEQUENTIAL, RANDOM, SHUFFLE, CYCLIC, UNIQUE, EXCLUSIVE }

    public static final int DEFAULT_MAX_ROWS = 100_000;
    public static final long DEFAULT_MAX_BYTES = 16L * 1024 * 1024;
    public static final PoolOptions SEQUENTIAL = new PoolOptions(Strategy.SEQUENTIAL);

    public record Wait(int capacity, Duration timeout) {
        public Wait {
            if (capacity < 1 || io.blaster.core.internal.time.NanoClock.toNanos(timeout) < 1) {
                throw new IllegalArgumentException("Wait capacity and timeout must be positive");
            }
        }
    }

    /** Payload budget includes a reservation for every row in the in-flight batch. */
    public record Prefetch(int batchSize, int maxBufferedRows, long maxBufferedBytes, long maxRowBytes) {
        public Prefetch {
            if (batchSize < 1 || batchSize > io.blaster.spi.data.DataBatch.MAX_ROWS || maxBufferedRows < 1
                    || maxRowBytes < 1 || maxRowBytes > maxBufferedBytes) {
                throw new IllegalArgumentException("Invalid prefetch batch or buffer limits");
            }
        }
    }

    public PoolOptions {
        Objects.requireNonNull(strategy, "strategy");
        if (prefetch != null && (strategy != Strategy.SEQUENTIAL || reuse)) {
            throw new IllegalArgumentException("Prefetch requires a sequential streaming pool");
        }
        if (leaseDuration != null && (strategy != Strategy.EXCLUSIVE
                || io.blaster.core.internal.time.NanoClock.toNanos(leaseDuration) < 1)) {
            throw new IllegalArgumentException("Lease requires exclusive delivery and a positive duration");
        }
        if (waitPolicy != null && strategy != Strategy.EXCLUSIVE) {
            throw new IllegalArgumentException("Wait requires exclusive delivery");
        }
        if (reuse && strategy != Strategy.SEQUENTIAL) {
            throw new IllegalArgumentException("Reuse requires sequential delivery");
        }
        if (uniqueKey != null && (strategy != Strategy.UNIQUE || uniqueKey.isBlank())) {
            throw new IllegalArgumentException("A non-blank key is supported only by unique delivery");
        }
        if (maxRows < 1 || maxBytes < 1) {
            throw new IllegalArgumentException("Snapshot limits must be positive");
        }
    }

    public PoolOptions(Strategy strategy, int maxRows, long maxBytes, Long seed, String uniqueKey, boolean reuse,
                       Wait waitPolicy, Duration leaseDuration) {
        this(strategy, maxRows, maxBytes, seed, uniqueKey, reuse, waitPolicy, leaseDuration, null);
    }

    public PoolOptions(Strategy strategy, int maxRows, long maxBytes, Long seed, String uniqueKey, boolean reuse,
                       Wait waitPolicy) {
        this(strategy, maxRows, maxBytes, seed, uniqueKey, reuse, waitPolicy, null);
    }

    public PoolOptions(Strategy strategy, int maxRows, long maxBytes, Long seed, String uniqueKey, boolean reuse) {
        this(strategy, maxRows, maxBytes, seed, uniqueKey, reuse, null);
    }

    public PoolOptions(Strategy strategy, int maxRows, long maxBytes, Long seed, String uniqueKey) {
        this(strategy, maxRows, maxBytes, seed, uniqueKey, false);
    }

    public PoolOptions(Strategy strategy, int maxRows, long maxBytes, Long seed) {
        this(strategy, maxRows, maxBytes, seed, null);
    }

    public PoolOptions(Strategy strategy) {
        this(strategy, DEFAULT_MAX_ROWS, DEFAULT_MAX_BYTES, null);
    }

    public boolean snapshot() {
        return strategy != Strategy.SEQUENTIAL || reuse;
    }
}
