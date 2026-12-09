package io.blaster.spi.state;

import java.util.Objects;
import java.util.UUID;

import io.blaster.api.state.StateScope;

/** Stable name of a storage owner inside one run. */
public record StateAddress(UUID runId, StateScope scope, String owner) {
    public StateAddress {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(scope, "scope");
        if (Objects.requireNonNull(owner, "owner").isBlank()) {
            throw new IllegalArgumentException("State owner must not be blank");
        }
    }
}
