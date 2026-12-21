package io.blaster.data.local;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import io.blaster.api.action.Action;
import io.blaster.api.data.DataPool;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.api.data.PoolException;
import io.blaster.api.data.PoolResult;
import io.blaster.bootstrap.Bootstrap;
import io.blaster.bootstrap.DataPlan;
import io.blaster.bootstrap.DataSourceSpec;
import io.blaster.bootstrap.PoolRequirement;
import io.blaster.bootstrap.PoolSpec;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class CsvPoolDiagnosticTest {
    @Test
    void reportsTheFileRecordAndFieldWithoutPublishingTheBadValue(@TempDir Path temp) throws Exception {
        var csv = temp.resolve("malformed.csv");
        var schema = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));
        var privateValue = "private-cell-value";

        Files.writeString(csv, "id\n101\n" + privateValue + "\n");

        var scenario = new ScenarioPlan("work", user -> Action.action("read", context -> {
            assertBadCsvDiagnostic(context.pool("orders"), csv, privateValue);
            return true;
        }));

        var plan = new RunPlan(List.of(scenario), new RunSettings(scenario.id(), 1));
        var declarations = new DataPlan(
                List.of(new DataSourceSpec<>("fixture", "csv", schema, new CsvDataProvider.Settings(csv))),
                List.of(PoolSpec.sequential("orders", "fixture")),
                Map.of(scenario.id(), List.of(new PoolRequirement("orders", schema))));

        var handle = new Bootstrap().start(plan, List.of(), declarations);
        var outcome = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(RunOutcome.Status.COMPLETED, outcome.status());
        assertEquals(1, outcome.iterationCounts().succeeded(), () -> outcome.actions().toString());
    }

    private static void assertBadCsvDiagnostic(DataPool pool, Path csv, String privateValue)
            throws InterruptedException {
        assertEquals(101, pool.next().orThrow().getLong("id"));

        var exception = assertThrows(PoolException.class, () -> pool.next().orThrow());
        assertEquals(PoolResult.Reason.SOURCE_FAILURE, exception.failure().reason());
        assertEquals("orders", exception.failure().pool());

        var diagnostic = exception.failure().diagnostic().orElseThrow();
        assertEquals(csv.toString(), diagnostic.source());
        assertEquals(2L, diagnostic.record());
        assertEquals("id", diagnostic.field());

        assertTrue(exception.getMessage().contains("malformed.csv (record 2, field id): Expected LONG"));
        assertFalse(exception.getMessage().contains(privateValue));
        assertNull(exception.getCause());

        assertEquals(exception.failure(), pool.next());
    }
}
