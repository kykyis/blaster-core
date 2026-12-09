package io.blaster.bootstrap;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.action.Action;
import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.run.RunHandle;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.spi.ProviderCatalog;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataProvider;
import io.blaster.spi.data.DataProviderCatalog;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DataPoolRunTest {
    private final DataSchema schema = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));
    private final AtomicInteger opens = new AtomicInteger();
    private final List<String> closed = new ArrayList<>();
    private final IOException openFailure = new IOException("Second cursor could not open");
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
                public DataCursor open(String settings, DataSchema schema) throws IOException {
                    opens.incrementAndGet();
                    if (settings.equals("broken")) {
                        throw openFailure;
                    }
                    return new DataCursor() {
                        private long index;

                        public Optional<DataRow> read() {
                            return Optional.of(DataRow.of(schema, ++index));
                        }

                        public void close() {
                            closed.add(settings);
                        }
                    };
                }
            }));

    @Test
    void sharesOneCursorAcrossRunScenarioAndUserScopesAndReopensOnEachStart() throws Exception {
        var observed = new ArrayList<Long>();
        var first = new ScenarioPlan("first", user -> Action.action("read", context -> {
            observed.add(context.pool("orders").next().orThrow().getLong("id"));
            return true;
        }), new Lifecycle<>(scope -> observed.add(scope.pool("orders").next().orThrow().getLong("id")),
                (scope, result) -> {
                }), Lifecycle.none());
        var second = new ScenarioPlan("second", user -> fail("Legacy fixed run selects the first scenario"),
                new Lifecycle<>(scope -> observed.add(scope.pool("orders").next().orThrow().getLong("id")),
                        (scope, result) -> {
                        }),
                Lifecycle.none());
        var plan = new RunPlan(List.of(first, second), new RunSettings("first", 1),
                new Lifecycle<>(scope -> observed.add(scope.pool("orders").next().orThrow().getLong("id")),
                        (scope, result) -> observed.add(scope.pool("orders").next().orThrow().getLong("id"))));
        var requirement = new PoolRequirement("orders", schema);
        var data = new DataPlan(List.of(source("rows", "ok")), List.of(PoolSpec.sequential("orders", "rows"),
                PoolSpec.sequential("unused", "rows")),
                Map.of("first", List.of(requirement), "second", List.of(requirement)),
                List.of(requirement));
        var prepared = bootstrap.preflight(plan, List.of(), data);
        assertEquals(0, opens.get());

        for (int attempt = 0; attempt < 2; attempt++) {
            var outcome = finish(prepared.start());
            assertEquals(RunOutcome.Status.COMPLETED, outcome.status());
            assertEquals(List.of(1L, 2L, 3L, 4L, 5L), observed);
            observed.clear();
        }
        assertEquals(2, opens.get());
        assertEquals(List.of("ok", "ok"), closed);
    }

    @Test
    void rollsBackAnOpenedPoolWhenTheNextOpenFailsBeforeAnyHooks() throws Exception {
        var scenario = new ScenarioPlan("work", user -> fail(), new Lifecycle<>(scope -> fail("No scenario setup"),
                (scope, result) -> fail("No scenario teardown")), Lifecycle.none());
        var plan = new RunPlan(List.of(scenario), new RunSettings("work", 1),
                new Lifecycle<>(scope -> fail("No run setup"), (scope, result) -> fail("No run teardown")));
        var data = new DataPlan(List.of(source("first", "ok"), source("second", "broken")),
                List.of(PoolSpec.sequential("a", "first"), PoolSpec.sequential("b", "second")),
                Map.of("work", List.of(new PoolRequirement("a", schema), new PoolRequirement("b", schema))));
        var outcome = finish(bootstrap.start(plan, List.of(), data));
        assertEquals(RunOutcome.Status.FAILED, outcome.status());
        assertEquals(RunOutcome.Window.NOT_STARTED, outcome.window());
        assertSame(openFailure, outcome.failure().cause());
        assertEquals(2, opens.get());
        assertEquals(List.of("ok"), closed);
    }

    private DataSourceSpec<String> source(String name, String settings) {
        return new DataSourceSpec<>(name, "fixture", schema, settings);
    }

    private static RunOutcome finish(RunHandle handle) throws Exception {
        var result = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        return result;
    }
}
