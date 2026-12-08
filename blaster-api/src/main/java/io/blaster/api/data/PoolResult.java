package io.blaster.api.data;

import java.util.Objects;

/** The result of one explicit delivery request. */
public sealed interface PoolResult {
    enum Reason { EMPTY, EXHAUSTED, SOURCE_FAILURE, CLOSED }

    record Delivered(DataRow row) implements PoolResult {
        public Delivered {
            Objects.requireNonNull(row, "row");
        }
    }

    record Unavailable(String pool, Reason reason) implements PoolResult {
        public Unavailable {
            Objects.requireNonNull(pool, "pool");
            Objects.requireNonNull(reason, "reason");
        }
    }

    default DataRow orThrow() {
        return switch (this) {
            case Delivered(var row) -> row;
            case Unavailable failure -> throw new PoolException(failure);
        };
    }
}
