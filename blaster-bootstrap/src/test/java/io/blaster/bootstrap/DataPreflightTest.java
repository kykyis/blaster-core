package io.blaster.bootstrap;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.PoolOptions;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.spi.ProviderCatalog;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataProvider;
import io.blaster.spi.data.DataProviderCatalog;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DataPreflightTest {
    private final DataSchema schema = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));
    private final AtomicInteger opens = new AtomicInteger();
    private final AtomicInteger hooks = new AtomicInteger();
    private final AtomicInteger validates = new AtomicInteger();
    private final Bootstrap bootstrap = new Bootstrap(new Runner(), ProviderCatalog.of(), DataProviderCatalog.of(
            new DataProvider<String>() {
                public String id() {
                    return "fixture";
                }
                public Class<String> settingsType() {
                    return String.class;
                }
                public Set<Capability> capabilities() {
                    return Set.of(Capability.CURSOR);
                }
                public void validate(String settings, DataSchema schema) {
                    validates.incrementAndGet();
                }
                public DataCursor open(String settings, DataSchema schema) {
                    opens.incrementAndGet();
                    return fail("Preflight must not open data");
                }
            }));
    private final RunPlan plan = new RunPlan(
            List.of(new ScenarioPlan("work", user -> fail("Preflight must not run work"))),
            new RunSettings("work", 1),
            new Lifecycle<>(scope -> hooks.incrementAndGet(), (scope, result) -> hooks.incrementAndGet()))
            .withExcludedScenarios(Map.of("disabled", "Disabled"));
    private final DataSourceSpec<String> source = new DataSourceSpec<>("rows", "fixture", schema, "settings");
    private final PoolSpec pool = PoolSpec.sequential("orders", "rows");

    @Test
    void resolvesSelectedRequirementsAndValidatesSourcesWithoutOpeningAnything() {
        var data = new DataPlan(List.of(source), List.of(pool, PoolSpec.sequential("unused", "rows")),
                Map.of("work", List.of(new PoolRequirement("orders", schema)),
                        "disabled", List.of(new PoolRequirement("undeclared", schema))));
        var prepared = bootstrap.preflight(plan, List.of(), data);
        assertEquals(List.of(pool), prepared.dataPools());
        assertEquals(1, validates.get());
    }

    @Test
    void givesLocatedDiagnosticsForInvalidDeclarationsAndRequirements() {
        reject(new DataPlan(List.of(source, source), List.of(pool), Map.of()), "/data/sources/rows/name");
        reject(new DataPlan(List.of(source), List.of(pool, pool), Map.of()), "/data/pools/orders/name");
        reject(new DataPlan(List.of(new DataSourceSpec<>("rows", "absent", schema, "x")), List.of(pool), Map.of()),
                "/data/sources/rows/provider");
        reject(new DataPlan(List.of(new DataSourceSpec<>("rows", "fixture", schema, 5)), List.of(pool), Map.of()),
                "/data/sources/rows/settings");
        reject(new DataPlan(List.of(source), List.of(pool),
                Map.of("work", List.of(new PoolRequirement("other", schema)))), "/scenarios/work/pools/other");
        var incompatible = new DataSchema(List.of(new DataSchema.Column("id", DataType.STRING)));
        reject(new DataPlan(List.of(source), List.of(pool),
                Map.of("work", List.of(new PoolRequirement("orders", incompatible)))),
                "/scenarios/work/pools/orders/columns/id");
    }

    @Test
    void rejectsUnknownRequirementOwnersBeforeOpeningSourcesOrInvokingHooks() {
        var data = new DataPlan(List.of(source), List.of(pool),
                Map.of("wrok", List.of(new PoolRequirement("orders", schema))));
        reject(data, "/scenarios/wrok/pools");
        var launch = assertThrows(DataValidationException.class, () -> bootstrap.start(plan, List.of(), data));
        assertEquals("/scenarios/wrok/pools", launch.pointer());
        assertEquals(0, validates.get());
        assertEquals(0, opens.get());
        assertEquals(0, hooks.get());
    }

    @Test
    void preservesFirstErrorAcrossPreflightPhases() {
        var invalidSource = new DataSourceSpec<>("broken", "absent", schema, "settings");
        var invalidPool = PoolSpec.sequential("broken", "missing");
        var missingRun = List.of(new PoolRequirement("run-missing", schema));
        var missingScenario = Map.of("work", List.of(new PoolRequirement("scenario-missing", schema)));

        var owner = assertThrows(DataValidationException.class, () -> bootstrap.preflight(plan, List.of(),
                new DataPlan(List.of(invalidSource), List.of(invalidPool),
                        Map.of("unknown", List.of()), missingRun)));
        assertEquals("/scenarios/unknown/pools", owner.pointer());
        assertEquals("Unknown scenario instance", owner.detail());

        var sourceError = assertThrows(DataValidationException.class, () -> bootstrap.preflight(plan, List.of(),
                new DataPlan(List.of(invalidSource), List.of(invalidPool), missingScenario, missingRun)));
        assertEquals("/data/sources/broken/provider", sourceError.pointer());

        var poolError = assertThrows(DataValidationException.class, () -> bootstrap.preflight(plan, List.of(),
                new DataPlan(List.of(source), List.of(invalidPool), missingScenario, missingRun)));
        assertEquals("/data/pools/broken/source", poolError.pointer());
        assertEquals("Unknown data source: missing", poolError.detail());

        var requirementError = assertThrows(DataValidationException.class, () -> bootstrap.preflight(plan, List.of(),
                new DataPlan(List.of(source), List.of(pool), missingScenario, missingRun)));
        assertEquals("/run/pools/run-missing", requirementError.pointer());
        assertEquals("Missing required data pool", requirementError.detail());
        assertEquals(0, opens.get());
        assertEquals(0, hooks.get());
    }

    @Test
    void returnsSelectedPoolsInDeclarationOrderRegardlessOfRequirementOrder() {
        var second = PoolSpec.sequential("second", "rows");
        var data = new DataPlan(List.of(source), List.of(pool, second), Map.of(),
                List.of(new PoolRequirement("second", schema), new PoolRequirement("orders", schema)));

        assertEquals(List.of(pool, second), bootstrap.preflight(plan, List.of(), data).dataPools());
        assertEquals(0, opens.get());
        assertEquals(0, hooks.get());
    }

    @Test
    void rejectsIndexingStreamingSourcesAndIncompatibleOptionsBeforeOpening() {
        for (var strategy : PoolSpec.Strategy.values()) {
            if (strategy != PoolSpec.Strategy.SEQUENTIAL) {
                var indexed = new PoolSpec("orders", "rows", PoolSpec.Scope.TEST, strategy, PoolSpec.Exhaustion.FAIL);
                reject(new DataPlan(List.of(source), List.of(indexed), Map.of()), "/data/pools/orders/strategy");
            }
        }
        var reuse = new PoolSpec("orders", "rows", PoolSpec.Scope.TEST, PoolSpec.Strategy.SEQUENTIAL,
                PoolSpec.Exhaustion.REUSE);
        reject(new DataPlan(List.of(source), List.of(reuse), Map.of()), "/data/pools/orders/strategy");
        var cyclicReuse = new PoolSpec("orders", "rows", PoolSpec.Scope.TEST, PoolSpec.Strategy.CYCLIC,
                PoolSpec.Exhaustion.REUSE);
        reject(new DataPlan(List.of(source), List.of(cyclicReuse), Map.of()), "/data/pools/orders");
        var prefetchedRandom = new PoolSpec("orders", "rows", PoolSpec.Scope.TEST, PoolSpec.Strategy.RANDOM,
                PoolSpec.Exhaustion.FAIL, 10, 100, null, null, null, null, new PoolOptions.Prefetch(2, 4, 100, 25));
        reject(new DataPlan(List.of(source), List.of(prefetchedRandom), Map.of()), "/data/pools/orders");
        assertEquals(0, opens.get());
        assertEquals(0, hooks.get());
    }

    private void reject(DataPlan data, String path) {
        assertEquals(path, assertThrows(DataValidationException.class,
                () -> bootstrap.preflight(plan, List.of(), data)).pointer());
    }
}
