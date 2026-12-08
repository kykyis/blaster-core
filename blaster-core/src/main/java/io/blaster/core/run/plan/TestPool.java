package io.blaster.core.run.plan;

import java.util.Objects;

import io.blaster.api.data.DataSchema;
import io.blaster.spi.data.DataCursor;

/** A resolved run-owned sequential pool and its fresh cursor factory. */
public record TestPool(String name, DataSchema schema, CursorFactory cursor) {
    @FunctionalInterface
    public interface CursorFactory {
        DataCursor open() throws Exception;
    }

    public TestPool {
        if (Objects.requireNonNull(name, "name").isBlank()) {
            throw new IllegalArgumentException("Pool name must not be blank");
        }
        Objects.requireNonNull(schema, "schema");
        Objects.requireNonNull(cursor, "cursor");
    }
}
