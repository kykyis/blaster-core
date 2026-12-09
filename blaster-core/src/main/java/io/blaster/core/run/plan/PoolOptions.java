package io.blaster.core.run.plan;

import java.util.Objects;

/** Delivery policy and per-instance snapshot budgets for a resolved pool. */
public record PoolOptions(Strategy strategy, int maxRows, long maxBytes, Long seed, String uniqueKey, boolean reuse) {
    public enum Strategy { SEQUENTIAL, RANDOM, SHUFFLE, CYCLIC, UNIQUE, EXCLUSIVE }

    public static final int DEFAULT_MAX_ROWS = 100_000;
    public static final long DEFAULT_MAX_BYTES = 16L * 1024 * 1024;
    public static final PoolOptions SEQUENTIAL = new PoolOptions(Strategy.SEQUENTIAL);

    public PoolOptions {
        Objects.requireNonNull(strategy, "strategy");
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
