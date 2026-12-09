package io.blaster.api.data;

import java.util.Objects;
import java.util.Optional;

/** The result of one explicit delivery request. */
public sealed interface PoolResult {
    enum Reason {
        EMPTY, EXHAUSTED, SOURCE_FAILURE, CLOSED, QUEUE_FULL, WAIT_TIMEOUT
    }

    record Delivered(DataRow row, boolean repeat) implements PoolResult {
        public Delivered(DataRow row) {
            this(row, false);
        }

        public Delivered {
            Objects.requireNonNull(row, "row");
        }
    }

    record Unavailable(String pool, Reason reason, Optional<SourceDiagnostic> diagnostic) implements PoolResult {
        public Unavailable {
            Objects.requireNonNull(pool, "pool");
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(diagnostic, "diagnostic");
            if (reason != Reason.SOURCE_FAILURE && diagnostic.isPresent()) {
                throw new IllegalArgumentException("Only a source failure carries a source diagnostic");
            }
        }

        public Unavailable(String pool, Reason reason) {
            this(pool, reason, Optional.empty());
        }
    }

    default DataRow orThrow() {
        return switch (this) {
            case Delivered delivered -> delivered.row();
            case Unavailable failure -> throw new PoolException(failure);
        };
    }
}
