package io.blaster.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.api.data.PoolResult;
import io.blaster.bootstrap.Bootstrap;
import io.blaster.bootstrap.PoolRequirement;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class DataConfigurationTest {
    private static final DataSchema SCHEMA = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));

    private static final String YAML = """
            schemaVersion: 1
            maxActiveUsers: 1
            scenarios:
              - name: live
                scenario: fixture
                model: {type: closed, vus: 1, duration: 50ms}
            data:
              sources:
                rows:
                  provider: csv
                  settings: {path: orders.csv}
                  columns:
                    - {name: id, type: long}
              pools:
                first: {source: rows, scope: test, strategy: unique, onExhaustion: fail, uniqueKey: id}
                second: {source: rows}
            """;

    @TempDir
    Path temp;

    @Test
    void preflightDoesNotOpenFilesAndBothPoolsHaveIndependentPositions() throws Exception {
        var setup = new AtomicInteger();
        var prepared = RunConfiguration.prepare(write(YAML), registry(setup), new Bootstrap());
        assertEquals(2, prepared.dataPools().size());
        assertEquals(0, setup.get());
        Files.writeString(temp.resolve("orders.csv"), "id\n1\n2\n");
        var handle = prepared.start();
        var outcome = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(RunOutcome.Status.COMPLETED, outcome.status());
        assertNull(outcome.failure());
        assertEquals(1, setup.get());
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    void reportsLocatedErrorsForInvalidDataWithoutOpeningAnything() throws Exception {
        reject(YAML.replace("uniqueKey: id", "uniqueKey: wrong"), "/data/pools/first/uniqueKey");
        reject(YAML.replace("uniqueKey: id", "uniqueKey: 3"), "/data/pools/first/uniqueKey");
        reject(YAML.replace("onExhaustion: fail", "onExhaustion: reuse"), "/data/pools/first/onExhaustion");

        reject(YAML.replace("strategy: unique", "strategy: sequential"), "/data/pools/first/uniqueKey");
        reject(YAML.replace("source: rows", "source: misspelled"), "/data/pools/first/source");

        reject(YAML.replace("provider: csv", "provider: unknown"), "/data/sources/rows/provider");
        reject(YAML.replace("orders.csv", "orders.csv, unknown: field"), "/data/sources/rows/settings/unknown");
        reject(YAML.replace("orders.csv", "'${ABSENT}'"), "/data/sources/rows/settings/path");
    }

    @Test
    void masksSensitivePathsDuringPreparationAndExecution() throws Exception {
        var registry = registry(new AtomicInteger());
        var invalid = assertThrows(ConfigException.class, () -> RunConfiguration.prepare(
                write(YAML.replace("orders.csv", "'${SECRET}'")), registry, new Bootstrap(),
                env -> "private-path\0"));
        assertEquals("/data/sources/rows/settings/path", invalid.pointer());
        assertFalse(invalid.getMessage().contains("private-path"));

        var prepared = RunConfiguration.prepare(write(YAML.replace("orders.csv", "'${SECRET}'")), registry,
                new Bootstrap(), env -> "private-path.csv");
        var handle = prepared.start();
        var missing = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(RunOutcome.Status.FAILED, missing.status());
        assertFalse(missing.failure().cause().getMessage().contains("private-path"));
        assertNull(missing.failure().cause().getCause());
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    void overlayPreservesIdentity() throws Exception {
        var file = write(YAML);
        var registry = registry(new AtomicInteger());
        var bootstrap = new Bootstrap();
        var original = RunConfiguration.prepare(file, registry, bootstrap).dataPools().getFirst();
        var override = new PoolOverride("first", Map.of("maxRows", 9));
        var updated = RunConfiguration.prepare(file, registry, bootstrap, name -> null, Map.of(), List.of(override))
                .dataPools().getFirst();
        assertEquals(9, updated.maxRows());

        assertEquals(original.name(), updated.name());
        assertEquals(original.source(), updated.source());
        assertEquals(original.scope(), updated.scope());
        assertEquals(original.strategy(), updated.strategy());
        assertEquals(original.uniqueKey(), updated.uniqueKey());
        assertEquals(original.maxBytes(), updated.maxBytes());
    }

    @Test
    void rejectsDuplicateOrIncompatiblePoolOverrides() throws Exception {
        var file = write(YAML);
        var registry = registry(new AtomicInteger());
        var bootstrap = new Bootstrap();
        var override = new PoolOverride("first", Map.of("maxRows", 9));

        assertEquals("/data/pools/first", assertThrows(ConfigException.class, () -> RunConfiguration.prepare(
                file, registry, bootstrap, name -> null, Map.of(), List.of(override, override))).pointer());

        for (var identity : List.of("source", "scope", "strategy", "schema", "name")) {
            assertEquals("/data/pools/first/" + identity,
                    assertThrows(ConfigException.class,
                            () -> RunConfiguration.prepare(file, registry, bootstrap, name -> null, Map.of(),
                                    List.of(new PoolOverride("first", Map.of(identity, "other")))))
                            .pointer());
        }

        assertEquals("/data/pools/second/maxRows", assertThrows(ConfigException.class, () -> RunConfiguration.prepare(
                file, registry, bootstrap, name -> null, Map.of(),
                List.of(new PoolOverride("second", Map.of("maxRows", 1))))).pointer());
    }

    @Test
    void yamlAndJavaAgreeOnByteBudgetsAndKeepCountsInIntegerRange() throws Exception {
        var registry = registry(new AtomicInteger());
        var bootstrap = new Bootstrap();
        for (long bytes : List.of(2_147_483_648L, Long.MAX_VALUE)) {
            var yaml = YAML.replace("path: orders.csv", "path: orders.csv, maxInputBytes: " + bytes
                    + ", maxRowCharacters: " + Integer.MAX_VALUE)
                    .replace("uniqueKey: id", "uniqueKey: id, maxBytes: " + bytes + ", maxRows: " + Integer.MAX_VALUE);
            var file = write(yaml);
            var config = RunYaml.read(file);
            var settings = config.data().sources().getFirst().settings().fields();
            assertEquals(bytes, settings.get("maxInputBytes"));
            assertEquals(Integer.MAX_VALUE, settings.get("maxRowCharacters"));

            var prepared = RunConfiguration.prepare(file, registry, bootstrap);
            var pool = prepared.dataPools().getFirst();
            assertEquals(Integer.MAX_VALUE, pool.maxRows());
            assertEquals(bytes, pool.maxBytes());

            var overlay = new PoolOverride("first", Map.of("maxBytes", bytes));
            var overridden = RunConfiguration.prepare(write(YAML), registry, bootstrap, env -> null,
                    Map.of(), List.of(overlay));
            assertEquals(pool.maxBytes(), overridden.dataPools().getFirst().maxBytes());
        }

    }

    @Test
    void rejectsByteBudgetsAndCountsOutsideTheirRanges() throws Exception {
        for (var value : List.of("0", "9223372036854775808")) {
            reject(YAML.replace("path: orders.csv", "path: orders.csv, maxInputBytes: " + value),
                    "/data/sources/rows/settings/maxInputBytes");
            reject(YAML.replace("uniqueKey: id", "uniqueKey: id, maxBytes: " + value), "/data/pools/first/maxBytes");
        }

        reject(YAML.replace("path: orders.csv", "path: orders.csv, maxRowCharacters: 2147483648"),
                "/data/sources/rows/settings/maxRowCharacters");
        reject(YAML.replace("uniqueKey: id", "uniqueKey: id, maxRows: 2147483648"), "/data/pools/first/maxRows");
    }

    @Test
    void reportsMissingEnvironmentBeforeDuplicateSourceColumn() throws Exception {
        var setup = new AtomicInteger();
        var registry = registry(setup);
        var bootstrap = new Bootstrap();
        var yaml = YAML.replace("orders.csv", "'${ORDERS_PATH}'")
                .replace("        - {name: id, type: long}",
                        "        - {name: id, type: long}\n        - {name: id, type: long}");
        var file = write(yaml);

        var missingEnvironment = assertThrows(ConfigException.class,
                () -> RunConfiguration.prepare(file, registry, bootstrap, name -> null));
        assertEquals(ConfigException.Kind.SEMANTIC, missingEnvironment.kind());
        assertEquals(file, missingEnvironment.source());
        assertEquals("/data/sources/rows/settings/path", missingEnvironment.pointer());
        assertEquals(11, missingEnvironment.line());
        assertEquals(24, missingEnvironment.column());

        var duplicateColumn = assertThrows(ConfigException.class,
                () -> RunConfiguration.prepare(file, registry, bootstrap,
                        name -> name.equals("ORDERS_PATH") ? "orders.csv" : null));
        assertEquals(ConfigException.Kind.SEMANTIC, duplicateColumn.kind());
        assertEquals(file, duplicateColumn.source());
        assertEquals("/data/sources/rows/columns/1/name", duplicateColumn.pointer());
        assertEquals(14, duplicateColumn.line());
        assertEquals(18, duplicateColumn.column());
        assertEquals(0, setup.get());
    }

    private void reject(String yaml, String pointer) throws Exception {
        var setup = new AtomicInteger();
        var invalid = assertThrows(ConfigException.class,
                () -> RunConfiguration.prepare(write(yaml), registry(setup), new Bootstrap(), env -> null));
        assertEquals(pointer, invalid.pointer());
        assertEquals(0, setup.get());
    }

    private Path write(String yaml) throws Exception {
        return Files.writeString(temp.resolve("run.yaml"), yaml);
    }

    private static ScenarioRegistry registry(AtomicInteger setup) {
        var scenario = new ScenarioPlan("fixture", context -> action("noop", user -> null),
                new Lifecycle<>(scope -> {
                    assertEquals(1L, scope.pool("first").next().orThrow().getLong("id"));
                    assertEquals(1L, scope.pool("second").next().orThrow().getLong("id"));
                    assertEquals(2L, scope.pool("first").next().orThrow().getLong("id"));
                    assertEquals(new PoolResult.Unavailable("first", PoolResult.Reason.EXHAUSTED),
                            scope.pool("first").next());
                    setup.incrementAndGet();
                }, (scope, result) -> {
                }), Lifecycle.none());
        return ScenarioRegistry.registered(Map.of("fixture", List.of(new PoolRequirement("first", SCHEMA),
                new PoolRequirement("second", SCHEMA))), List.of(),
                new ScenarioRegistry.Registration(scenario, List.of()));
    }
}
