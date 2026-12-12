import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import io.blaster.api.action.Action;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.bootstrap.Bootstrap;
import io.blaster.bootstrap.DataPlan;
import io.blaster.bootstrap.DataSourceSpec;
import io.blaster.bootstrap.PoolRequirement;
import io.blaster.bootstrap.PoolSpec;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.data.local.CsvDataProvider;

class DataPoolExample {
    public static void main(String[] args) throws Exception {
        var schema = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG),
                new DataSchema.Column("sku", DataType.STRING)));
        var scenario = new ScenarioPlan("orders", user -> Action.action("readOrder", context -> {
            var row = context.pool("orders").next().orThrow();
            System.out.println(row.getLong("id") + " " + row.get("sku", String.class));
            return true;
        }));
        var settings = new RunSettings(scenario.id(), 1, 1, new IterationPolicy(2, null));
        var plan = new RunPlan(List.of(scenario), settings);
        var source = new DataSourceSpec<>("fixture", "csv", schema, new CsvDataProvider.Settings(Path.of(args[0])));
        var data = new DataPlan(List.of(source), List.of(PoolSpec.sequential("orders", "fixture")),
                Map.of(scenario.id(), List.of(new PoolRequirement("orders", schema))));
        var handle = new Bootstrap().start(plan, List.of(), data);
        var outcome = handle.outcome().toCompletableFuture().get(10, TimeUnit.SECONDS);

        handle.cleanup().toCompletableFuture().get(10, TimeUnit.SECONDS);

        if (outcome.status() != RunOutcome.Status.COMPLETED || outcome.iterationCounts().succeeded() != 2) {
            throw new IllegalStateException("CSV example did not complete two iterations", outcome.failure() == null
                    ? null
                    : outcome.failure().cause());
        }
    }
}
