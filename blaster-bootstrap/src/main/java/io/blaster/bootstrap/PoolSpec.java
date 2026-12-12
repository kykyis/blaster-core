package io.blaster.bootstrap;

import java.time.Duration;
import java.util.Objects;

import io.blaster.core.run.plan.PoolOptions;

/** Selects the owner and delivery policy of a named source binding. */
public record PoolSpec(String name, String source, Scope scope, Strategy strategy, Exhaustion onExhaustion,
        int maxRows, long maxBytes, Long seed, String uniqueKey, PoolOptions.Wait waitPolicy, Duration leaseDuration,
        PoolOptions.Prefetch prefetch) {
    public enum Scope {
        USER, SCENARIO, WORKER, TEST
    }

    public enum Strategy {
        SEQUENTIAL, RANDOM, SHUFFLE, CYCLIC, UNIQUE, EXCLUSIVE
    }

    public enum Exhaustion {
        FAIL, REUSE, WAIT
    }

    public PoolSpec {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(strategy, "strategy");
        Objects.requireNonNull(onExhaustion, "onExhaustion");
    }

    public PoolSpec(String name, String source, Scope scope, Strategy strategy, Exhaustion onExhaustion) {
        this(name, source, scope, strategy, onExhaustion, PoolOptions.DEFAULT_MAX_ROWS, PoolOptions.DEFAULT_MAX_BYTES,
                null);
    }

    public PoolSpec(String name, String source, Scope scope, Strategy strategy, Exhaustion onExhaustion,
            int maxRows, long maxBytes, Long seed) {
        this(name, source, scope, strategy, onExhaustion, maxRows, maxBytes, seed, null);
    }

    public PoolSpec(String name, String source, Scope scope, Strategy strategy, Exhaustion onExhaustion,
            int maxRows, long maxBytes, Long seed, String uniqueKey) {
        this(name, source, scope, strategy, onExhaustion, maxRows, maxBytes, seed, uniqueKey, null);
    }

    public PoolSpec(String name, String source, Scope scope, Strategy strategy, Exhaustion onExhaustion,
            int maxRows, long maxBytes, Long seed, String uniqueKey, PoolOptions.Wait waitPolicy) {
        this(name, source, scope, strategy, onExhaustion, maxRows, maxBytes, seed, uniqueKey, waitPolicy, null);
    }

    public PoolSpec(String name, String source, Scope scope, Strategy strategy, Exhaustion onExhaustion,
            int maxRows, long maxBytes, Long seed, String uniqueKey, PoolOptions.Wait waitPolicy,
            Duration leaseDuration) {
        this(name, source, scope, strategy, onExhaustion, maxRows, maxBytes, seed, uniqueKey, waitPolicy, leaseDuration,
                null);
    }

    PoolOptions options() {
        if ((onExhaustion == Exhaustion.WAIT) != (waitPolicy != null)) {
            throw new IllegalArgumentException("Wait requires queue capacity and timeout");
        }
        return new PoolOptions(PoolOptions.Strategy.valueOf(strategy.name()), maxRows, maxBytes, seed, uniqueKey,
                onExhaustion == Exhaustion.REUSE, waitPolicy, leaseDuration, prefetch);
    }

    public static PoolSpec sequential(String name, String source) {
        return new PoolSpec(name, source, Scope.TEST, Strategy.SEQUENTIAL, Exhaustion.FAIL);
    }
}
