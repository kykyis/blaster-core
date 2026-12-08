package io.blaster.bootstrap;

import java.util.Objects;

import io.blaster.api.data.DataSchema;

/** A named pool and the columns its consumer requires. */
public record PoolRequirement(String pool, DataSchema schema) {
    public PoolRequirement {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(schema, "schema");
    }
}
