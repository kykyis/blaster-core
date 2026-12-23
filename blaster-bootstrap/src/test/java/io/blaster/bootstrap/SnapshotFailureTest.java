package io.blaster.bootstrap;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.api.data.SourceDiagnostic;
import io.blaster.api.failure.Failure;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.spi.ProviderCatalog;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataProvider;
import io.blaster.spi.data.DataProviderCatalog;
import io.blaster.spi.data.SourceReadException;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SnapshotFailureTest {
    @Test
    void sanitizesPluginReadAndCloseFailuresAndPreservesAnExplicitDiagnostic() throws Exception {
        var safe = new SourceDiagnostic("fixture.json", 3L, 7L, "id", "Expected LONG");
        var ordinary = new IOException("private row");
        ordinary.initCause(new IOException("private root cause"));
        var located = new SourceReadException(safe);
        located.addSuppressed(new IOException("private secondary failure"));
        var schema = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));

        for (var supplied : List.of(ordinary, located)) {
            var closes = new AtomicInteger();
            var provider = new FailingProvider(supplied, closes);
            var bootstrap = new Bootstrap(new Runner(), ProviderCatalog.of(), DataProviderCatalog.of(provider));

            var source = new DataSourceSpec<>("rows", "fixture", schema, "settings");
            var pool = new PoolSpec("ids", "rows", PoolSpec.Scope.TEST, PoolSpec.Strategy.RANDOM,
                    PoolSpec.Exhaustion.FAIL);
            var data = new DataPlan(List.of(source), List.of(pool),
                    Map.of("work", List.of(new PoolRequirement("ids", schema))));
            var plan = new RunPlan(List.of(new ScenarioPlan("work", user -> fail("Snapshot preparation must fail"))),
                    new RunSettings("work", 1));

            var handle = bootstrap.start(plan, List.of(), data);
            var outcome = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
            handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);

            assertEquals(RunOutcome.Status.FAILED, outcome.status());
            assertEquals(Failure.Phase.SETUP, outcome.failure().phase());
            var cause = assertInstanceOf(SourceReadException.class, outcome.failure().cause());
            assertEquals(supplied == located
                    ? safe
                    : new SourceDiagnostic("ids", null, null, null, "Could not read the data source"),
                    cause.diagnostic());
            assertNull(cause.getCause());
            assertEquals(1, cause.getSuppressed().length);

            var cleanup = assertInstanceOf(SourceReadException.class, cause.getSuppressed()[0]);
            assertEquals("Could not close the data source", cleanup.diagnostic().detail());
            assertNull(cleanup.getCause());
            assertEquals(0, cleanup.getSuppressed().length);
            assertEquals(1, closes.get());
        }
    }
    private record FailingProvider(IOException failure, AtomicInteger closes) implements DataProvider<String> {
        @Override
        public String id() {
            return "fixture";
        }

        @Override
        public Class<String> settingsType() {
            return String.class;
        }

        @Override
        public Set<Capability> capabilities() {
            return Set.of(Capability.CURSOR, Capability.FINITE);
        }

        @Override
        public DataCursor open(String settings, DataSchema schema) {
            return new DataCursor() {
                @Override
                public Optional<DataRow> read() throws IOException {
                    throw failure;
                }

                @Override
                public void close() throws IOException {
                    closes.incrementAndGet();
                    throw new IOException("private close failure");
                }
            };
        }
    }

}
