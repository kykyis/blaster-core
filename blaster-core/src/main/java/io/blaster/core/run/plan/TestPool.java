package io.blaster.core.run.plan;

import java.util.Objects;
import java.util.Set;

import io.blaster.api.data.DataSchema;
import io.blaster.api.state.StateScope;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataSeed;

/** A resolved pool declaration and its fresh cursor factory. */
public record TestPool(String name, DataSchema schema, CursorFactory cursor, PoolOptions options, DataSeed seed,
        StateScope scope, Set<String> scenarios) {
    @FunctionalInterface
    public interface CursorFactory {
        DataCursor open() throws Exception;

        default DataCursor open(DataSeed seed) throws Exception {
            return open();
        }
    }

    @FunctionalInterface
    public interface ScopedCursorFactory {
        DataCursor open(DataSeed seed) throws Exception;
    }

    public TestPool(String name, DataSchema schema, CursorFactory cursor, PoolOptions options, DataSeed seed) {
        this(name, schema, cursor, options, seed, StateScope.TEST, Set.of());
    }

    public static TestPool scoped(String name, DataSchema schema, ScopedCursorFactory factory, PoolOptions options,
            DataSeed seed, StateScope scope, Set<String> scenarios) {
        Objects.requireNonNull(factory, "factory");
        return new TestPool(name, schema, new CursorFactory() {
            @Override
            public DataCursor open() throws Exception {
                return factory.open(seed);
            }

            @Override
            public DataCursor open(DataSeed owner) throws Exception {
                return factory.open(owner);
            }
        }, options, seed, scope, scenarios);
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
        if (Objects.requireNonNull(scope, "scope") == StateScope.GLOBAL) {
            throw new IllegalArgumentException("Data pools do not support GLOBAL scope");
        }
        scenarios = Set.copyOf(scenarios);
    }
}
