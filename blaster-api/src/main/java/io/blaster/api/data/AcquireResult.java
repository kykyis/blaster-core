package io.blaster.api.data;

import java.util.Objects;

/** The result of acquiring an exclusive row. */
public sealed interface AcquireResult {
    record Acquired(DataLease lease) implements AcquireResult {
        public Acquired {
            Objects.requireNonNull(lease, "lease");
        }
    }

    record Unavailable(PoolResult.Unavailable failure) implements AcquireResult {
        public Unavailable {
            Objects.requireNonNull(failure, "failure");
        }
    }

    default DataLease orThrow() {
        return switch (this) {
            case Acquired acquired -> acquired.lease();
            case Unavailable unavailable -> throw new PoolException(unavailable.failure());
        };
    }
}
