package io.blaster.core.run.plan;

import java.util.Objects;

import io.blaster.api.data.DataSchema;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataSeed;

/** A resolved run-owned pool and its fresh cursor factory. */
public record TestPool(String name, DataSchema schema, CursorFactory cursor, PoolOptions options, DataSeed seed) {
    @FunctionalInterface
    public interface CursorFactory {
        DataCursor open() throws Exception;
    }

    public TestPool(String name, DataSchema schema, CursorFactory cursor) {
        this(name, schema, cursor, PoolOptions.SEQUENTIAL, new DataSeed(0, name, "TEST"));
    }

    public TestPool {
        if (Objects.requireNonNull(name, "name").isBlank()) {
            throw new IllegalArgumentException("Pool name must not be blank");
        }
        Objects.requireNonNull(schema, "schema");
        Objects.requireNonNull(cursor, "cursor");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(seed, "seed");
    }
}
