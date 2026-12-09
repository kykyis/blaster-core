package io.blaster.bootstrap;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Java data declarations and requirements keyed by effective scenario instance ID. */
public record DataPlan(List<DataSourceSpec<?>> sources, List<PoolSpec> pools,
                       Map<String, List<PoolRequirement>> scenarioRequirements, List<PoolRequirement> runRequirements, long seed) {
    public static final DataPlan EMPTY = new DataPlan(List.of(), List.of(), Map.of(), List.of());

    public DataPlan {
        sources = List.copyOf(sources);
        pools = List.copyOf(pools);
        var requirements = new LinkedHashMap<String, List<PoolRequirement>>();
        scenarioRequirements.forEach((id, poolsForScenario) -> requirements.put(id, List.copyOf(poolsForScenario)));
        scenarioRequirements = Collections.unmodifiableMap(requirements);
        runRequirements = List.copyOf(runRequirements);
    }

    public DataPlan(List<DataSourceSpec<?>> sources, List<PoolSpec> pools,
                    Map<String, List<PoolRequirement>> scenarioRequirements, List<PoolRequirement> runRequirements) {
        this(sources, pools, scenarioRequirements, runRequirements, 0);
    }

    public DataPlan(List<DataSourceSpec<?>> sources, List<PoolSpec> pools,
                    Map<String, List<PoolRequirement>> scenarioRequirements) {
        this(sources, pools, scenarioRequirements, List.of());
    }
}
