package io.blaster.api.data;

import java.util.Map;
import java.util.Objects;

/** Immutable lookup of the pools available to a context. */
public final class NamedDataPools {
    private static final NamedDataPools EMPTY = new NamedDataPools(Map.of());
    private final Map<String, DataPool> pools;

    public NamedDataPools(Map<String, DataPool> pools) {
        this.pools = Map.copyOf(pools);
    }

    public static NamedDataPools empty() {
        return EMPTY;
    }

    public DataPool require(String name) {
        var pool = pools.get(Objects.requireNonNull(name, "name"));
        if (pool == null) {
            throw new IllegalArgumentException("Unknown data pool: " + name);
        }
        return pool;
    }
}
