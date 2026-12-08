package io.blaster.bootstrap;

import java.util.Objects;

/** Selects the owner and delivery policy of a named source binding. */
public record PoolSpec(String name, String source, Scope scope, Strategy strategy, Exhaustion onExhaustion) {
    public enum Scope { USER, SCENARIO, WORKER, TEST }
    public enum Strategy { SEQUENTIAL }
    public enum Exhaustion { FAIL }

    public PoolSpec {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(strategy, "strategy");
        Objects.requireNonNull(onExhaustion, "onExhaustion");
    }

    public static PoolSpec sequential(String name, String source) {
        return new PoolSpec(name, source, Scope.TEST, Strategy.SEQUENTIAL, Exhaustion.FAIL);
    }
}
