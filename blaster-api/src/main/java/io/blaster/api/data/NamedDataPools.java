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

    /** Combines bindings visible at successive lifecycle scopes. */
    public NamedDataPools with(Map<String, DataPool> additions) {
        if (additions.isEmpty()) {
            return this;
        }
        var merged = new java.util.LinkedHashMap<>(pools);
        additions.forEach((name, pool) -> {
            if (merged.putIfAbsent(name, pool) != null) {
                throw new IllegalArgumentException("Duplicate resolved pool: " + name);
            }
        });
        return new NamedDataPools(merged);
    }

    public DataPool require(String name) {
        var pool = pools.get(Objects.requireNonNull(name, "name"));
        if (pool == null) {
            throw new IllegalArgumentException("Unknown data pool: " + name);
        }
        return pool;
    }
}
