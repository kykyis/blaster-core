package io.blaster.bootstrap;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.blaster.api.data.DataSchema;
import io.blaster.api.state.StateScope;
import io.blaster.core.run.plan.PoolOptions;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.TestPool;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataProvider;
import io.blaster.spi.data.DataProviderCatalog;
import io.blaster.spi.data.DataSeed;

final class DataPreflight {
    record Source<S>(DataProvider<S> provider, S settings, DataSchema schema, boolean finite) {
        DataCursor open(DataSeed seed) throws Exception {
            return provider.open(settings, schema, seed);
        }
    }

    record Selection(PoolSpec pool, Source<?> source, DataSeed seed, PoolOptions options, Set<String> scenarios) {
        TestPool binding() {
            return TestPool.scoped(pool.name(), source.schema(), source::open, options, seed,
                    StateScope.valueOf(pool.scope().name()), scenarios);
        }
    }

    private DataPreflight() {
    }

    static List<Selection> resolve(RunPlan plan, DataPlan data, DataProviderCatalog catalog) {
        validateRequirementOwners(plan, data);

        var sources = indexSources(data, catalog);

        var pools = resolvePools(data, sources);
        var needed = new LinkedHashSet<String>();

        require(data.runRequirements(), "/run/pools", null, pools, needed);
        for (var scenario : plan.preparedScenarios()) {
            var path = scenarioPoolsPath(scenario.id());
            require(data.scenarioRequirements().getOrDefault(scenario.id(), List.of()), path, scenario.id(), pools,
                    needed);
        }
        return pools.values().stream().filter(entry -> needed.contains(entry.pool().name())).toList();
    }

    private static Map<String, Source<?>> indexSources(DataPlan data, DataProviderCatalog catalog) {
        var sources = new LinkedHashMap<String, Source<?>>();
        for (var spec : data.sources()) {
            var path = "/data/sources/" + escape(spec.name());
            unique(sources, spec.name(), path);
            DataProvider<?> provider;
            try {
                provider = catalog.require(spec.providerId());
            } catch (IllegalArgumentException unknown) {
                throw new DataValidationException(path + "/provider", unknown.getMessage());
            }
            sources.put(spec.name(), resolveSource(provider, spec, path));
        }
        return sources;
    }

    private static Map<String, Selection> resolvePools(DataPlan data, Map<String, Source<?>> sources) {
        var pools = new LinkedHashMap<String, Selection>();
        for (var pool : data.pools()) {
            var path = "/data/pools/" + escape(pool.name());
            unique(pools, pool.name(), path);

            var source = sources.get(pool.source());
            if (source == null) {
                throw new DataValidationException(path + "/source", "Unknown data source: " + pool.source());
            }

            PoolOptions options;
            try {
                options = pool.options();
            } catch (IllegalArgumentException invalid) {
                throw new DataValidationException(path, invalid.getMessage());
            }
            if (options.uniqueKey() != null) {
                try {
                    source.schema().column(options.uniqueKey());
                } catch (IllegalArgumentException unknown) {
                    throw new DataValidationException(path + "/uniqueKey", "Unknown key column");
                }
            }
            if (options.snapshot() && !source.finite()) {
                throw new DataValidationException(path + "/strategy", "Policy requires a finite source");
            }

            pools.put(pool.name(), new Selection(pool, source,
                    new DataSeed(data.seed(), pool.name(), pool.scope().name()), options, new LinkedHashSet<>()));
        }
        return pools;
    }

    private static void validateRequirementOwners(RunPlan plan, DataPlan data) {
        if (data.scenarioRequirements().isEmpty()) {
            return;
        }
        var known = new HashSet<>(plan.excludedScenarios().keySet());
        plan.scenarios().forEach(scenario -> known.add(scenario.id()));
        for (var id : data.scenarioRequirements().keySet()) {
            if (!known.contains(id)) {
                throw new DataValidationException(scenarioPoolsPath(String.valueOf(id)), "Unknown scenario instance");
            }
        }
    }

    private static String scenarioPoolsPath(String id) {
        return "/scenarios/" + escape(id) + "/pools";
    }

    private static <S> Source<S> resolveSource(DataProvider<S> provider, DataSourceSpec<?> spec, String path) {
        try {
            var type = provider.settingsType();
            if (!type.isInstance(spec.settings())) {
                throw new DataValidationException(path + "/settings", "Expected settings of type " + type.getName());
            }
            var settings = type.cast(spec.settings());
            var capabilities = Set.copyOf(provider.capabilities(settings));
            if (!capabilities.contains(DataProvider.Capability.CURSOR)) {
                throw new DataValidationException(path + "/provider", "Provider does not support cursor delivery");
            }
            provider.validate(settings, spec.schema());
            return new Source<>(provider, settings, spec.schema(),
                    capabilities.contains(DataProvider.Capability.FINITE));
        } catch (DataValidationException problem) {
            throw problem;
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            throw new DataValidationException(path + "/settings",
                    "Data provider validation failed (" + failure.getClass().getName() + ")");
        }
    }

    private static void require(List<PoolRequirement> requirements, String path, String scenario,
            Map<String, Selection> pools,
            Set<String> needed) {
        for (var requirement : requirements) {
            var name = requirement.pool();
            var itemPath = path + "/" + escape(name);
            var selected = pools.get(name);
            if (selected == null) {
                throw new DataValidationException(itemPath, "Missing required data pool");
            }

            var scope = selected.pool().scope();
            if (scenario == null && (scope == PoolSpec.Scope.SCENARIO || scope == PoolSpec.Scope.USER)) {
                throw new DataValidationException(itemPath, "Run hooks cannot require this pool scope");
            }
            if (scenario != null) {
                selected.scenarios().add(scenario);
            }

            for (var column : requirement.schema().columns()) {
                var field = itemPath + "/columns/" + escape(column.name());
                DataSchema.Column declared;
                try {
                    declared = selected.source().schema().column(column.name());
                } catch (IllegalArgumentException unknown) {
                    throw new DataValidationException(field, "Required column is missing");
                }
                if (column.type() != declared.type() || !column.nullable() && declared.nullable()) {
                    throw new DataValidationException(field, "Required column is incompatible");
                }
            }

            needed.add(name);
        }
    }

    private static void unique(Map<String, ?> index, String name, String path) {
        if (name.isBlank() || index.containsKey(name)) {
            throw new DataValidationException(path + "/name", "Expected a unique non-blank name");
        }
    }

    private static String escape(String name) {
        return name.replace("~", "~0").replace("/", "~1");
    }
}
