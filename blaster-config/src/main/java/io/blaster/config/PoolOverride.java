package io.blaster.config;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.blaster.bootstrap.PoolSpec;

/** Java changes to settings of one pool already declared in the file. */
public record PoolOverride(String pool, Map<String, ?> settings) {
    public PoolOverride {
        Objects.requireNonNull(pool, "pool");
        settings = Map.copyOf(settings);
    }

    @Override
    public String toString() {
        return "PoolOverride[" + pool + "]";
    }

    static List<PoolSpec> apply(ClosedConfig config, List<PoolOverride> overrides) {
        if (overrides.isEmpty()) {
            return config.data().pools();
        }
        var byName = new LinkedHashMap<String, PoolSpec>();
        config.data().pools().forEach(pool -> byName.put(pool.name(), pool));
        var seen = new HashSet<String>();
        for (var override : overrides) {
            var name = override.pool();
            var path = "/data/pools/" + RunYaml.escape(name);
            var original = byName.get(name);
            if (original == null) {
                throw config.error(ConfigException.Kind.SEMANTIC, path, "Java override refers to an unknown pool");
            }
            if (!seen.add(name)) {
                throw config.error(ConfigException.Kind.SEMANTIC, path, "Duplicate Java pool override");
            }
            byName.put(name, override.apply(config, path, original));
        }
        return new ArrayList<>(byName.values());
    }

    private PoolSpec apply(ClosedConfig config, String path, PoolSpec spec) {
        int maxRows = spec.maxRows();
        long maxBytes = spec.maxBytes();
        String key = spec.uniqueKey();
        Long seed = spec.seed();
        for (var field : settings.entrySet()) {
            var pointer = path + "/" + RunYaml.escape(field.getKey());
            var value = field.getValue();
            switch (field.getKey()) {
                case "maxRows" -> {
                    requireSnapshot(config, pointer, spec);
                    long rows = integer(config, pointer, value);
                    if (rows < 1 || rows > Integer.MAX_VALUE) {
                        throw config.error(ConfigException.Kind.SEMANTIC, pointer,
                                "Expected a positive 32-bit row limit");
                    }
                    maxRows = (int) rows;
                }
                case "maxBytes" -> {
                    requireSnapshot(config, pointer, spec);
                    maxBytes = integer(config, pointer, value);
                    if (maxBytes < 1) {
                        throw config.error(ConfigException.Kind.SEMANTIC, pointer, "Expected a positive payload limit");
                    }
                }
                case "uniqueKey" -> {
                    if (spec.strategy() != PoolSpec.Strategy.UNIQUE || !(value instanceof String text)
                            || text.isBlank()) {
                        throw config.error(ConfigException.Kind.SEMANTIC, pointer,
                                "Expected a key column for unique delivery");
                    }
                    key = text;
                }
                case "seed" -> seed = integer(config, pointer, value);
                default ->
                    throw config.error(ConfigException.Kind.SEMANTIC, pointer, "Field cannot be overridden from Java");
            }
        }
        return new PoolSpec(spec.name(), spec.source(), spec.scope(), spec.strategy(), spec.onExhaustion(),
                maxRows, maxBytes, seed, key, spec.waitPolicy(), spec.leaseDuration(), spec.prefetch());
    }

    private static void requireSnapshot(ClosedConfig config, String path, PoolSpec pool) {
        if (pool.strategy() != PoolSpec.Strategy.UNIQUE) {
            throw config.error(ConfigException.Kind.SEMANTIC, path, "Snapshot budget requires unique delivery");
        }
    }

    private static long integer(ClosedConfig config, String path, Object value) {
        if (value instanceof Integer number) {
            return number.longValue();
        }
        if (value instanceof Long number) {
            return number;
        }
        throw config.error(ConfigException.Kind.SEMANTIC, path, "Expected an integer");
    }
}
