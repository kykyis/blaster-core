package io.blaster.cli;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.config.ConfigException;
import io.blaster.config.RunConfiguration;
import io.blaster.config.ScenarioRegistry;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.http.client.HttpClient;
import io.blaster.http.client.HttpClientSettings;
import io.blaster.spi.ProtocolProvider;
import io.blaster.spi.ProviderCatalog;
import io.blaster.spi.TransportScope;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class LauncherTest {
    @TempDir
    Path temp;

    @Test
    void validatesThroughPreflightWithoutExecutingTheScenario() throws Exception {
        var launcher = new Launcher(new ScenarioRegistry(List.of(new ScenarioPlan("work", user -> fail()))),
                new Bootstrap(new Runner(), ProviderCatalog.of()));
        var path = Files.writeString(temp.resolve("launch.yaml"), """
                schemaVersion: 1
                maxActiveUsers: 1
                scenarios:
                  - name: orders
                    scenario: work
                    model: {type: closed, vus: 1, duration: 10ms}
                clients: {}
                """);
        var output = invoke(launcher, "validate", path.toString());
        assertEquals(0, output.code());
        assertTrue(output.out().contains("Configuration valid: orders"));
        var invalid = Files.writeString(path, Files.readString(path).replace("scenario: work", "scenario: missing"));
        var rejected = invoke(launcher, "validate", invalid.toString());
        assertEquals(2, rejected.code());
        assertTrue(rejected.err().contains("/scenarios/0/scenario"));
        var rejectedRun = invoke(launcher, "run", invalid.toString());
        assertEquals(rejected, rejectedRun);
    }

    @Test
    void rejectsMissingOrRenamedRequiredClientsBeforeStartingEitherCommand() throws Exception {
        var providerCalls = new AtomicInteger();
        var scenarioCalls = new AtomicInteger();
        var provider = new UnopenedProvider(providerCalls);
        var scenario = new ScenarioPlan("work", user -> {
            scenarioCalls.incrementAndGet();
            return fail("No iteration may be built");
        });

        var registry = ScenarioRegistry.registered(new ScenarioRegistry.Registration(scenario, List.of("orders")));
        var launcher = new Launcher(registry, new Bootstrap(new Runner(), ProviderCatalog.of(provider)));

        var yaml = """
                schemaVersion: 1
                maxActiveUsers: 1
                scenarios:
                  - name: orders
                    scenario: work
                    model: {type: closed, vus: 1, duration: 10ms}
                """;
        var file = temp.resolve("required.yaml");
        var expected = new Output(2, "",
                file + ":1:1 /clients/orders: Missing required client 'orders'" + System.lineSeparator());

        for (var clients : List.of("", "clients: {}\n",
                "clients: {unrelated: {protocol: http, baseUrl: 'http://localhost:8080'}}\n")) {
            Files.writeString(file, yaml + clients);
            assertEquals(expected, invoke(launcher, "validate", file.toString()));
            assertEquals(expected, invoke(launcher, "run", file.toString()));
        }

        assertEquals(0, providerCalls.get());
        assertEquals(0, scenarioCalls.get());
    }

    @Test
    void masksEnvironmentValuesInProviderRejectionsAndUnexpectedPreflightFailures() throws Exception {
        var path = Files.writeString(temp.resolve("launch.yaml"), """
                schemaVersion: 1
                maxActiveUsers: 1
                scenarios:
                  - name: orders
                    scenario: work
                    model: {type: closed, vus: 1, duration: 10ms}
                clients: {orders: {protocol: http, baseUrl: '${ORDERS_URL}'}}
                """);
        var url = "https://example.invalid/private-orders-fixture/";
        var validations = new AtomicInteger();
        var opens = new AtomicInteger();

        for (boolean rejected : List.of(true, false)) {
            var provider = new FailingProvider(url, rejected, validations, opens);
            var registry = new ScenarioRegistry(List.of(new ScenarioPlan("work", user -> fail())));
            var launcher = new Launcher(registry, new Bootstrap(new Runner(), ProviderCatalog.of(provider)),
                    name -> "ORDERS_URL".equals(name) ? url : null);

            var validation = invoke(launcher, "validate", path.toString());
            assertEquals(validation, invoke(launcher, "run", path.toString()));

            assertEquals(rejected ? 2 : 3, validation.code(), validation.err());
            assertTrue(validation.out().isEmpty());
            assertTrue(validation.err().contains(path.toString()));
            assertTrue(validation.err().contains("/clients/orders/baseUrl"));
            assertTrue(validation.err().contains("ORDERS_URL"));
            assertTrue(validation.err().contains(rejected ? "IllegalArgumentException" : "IllegalStateException"));
            assertFalse(validation.err().contains(url));
        }

        assertEquals(4, validations.get());
        assertEquals(0, opens.get());
    }

    @Test
    void hidesProviderMessagesAfterDecodingLiteralAndEnvironmentSettings() throws Exception {
        var url = "https://example.invalid/dummy-canary/";
        var validations = new AtomicInteger();
        var opens = new AtomicInteger();
        var provider = new FailingProvider(url, true, validations, opens);
        var registry = new ScenarioRegistry(List.of(new ScenarioPlan("work", user -> fail())));
        var bootstrap = new Bootstrap(new Runner(), ProviderCatalog.of(provider));
        var launcher = new Launcher(registry, bootstrap, key -> url);

        for (var value : List.of("${ORDERS_URL}", url)) {
            var path = Files.writeString(temp.resolve("launch.yaml"), """
                    schemaVersion: 1
                    maxActiveUsers: 1
                    scenarios:
                      - name: orders
                        scenario: work
                        model: {type: closed, vus: 1, duration: 10ms}
                    clients: {orders: {protocol: http, settings: {baseUrl: '%s'}}}
                    """.formatted(value));

            var failure = assertThrows(ConfigException.class,
                    () -> RunConfiguration.prepare(path, registry, bootstrap, key -> url));
            var validation = invoke(launcher, "validate", path.toString());
            assertEquals(validation, invoke(launcher, "run", path.toString()));

            assertEquals(ConfigException.Kind.SEMANTIC, failure.kind());
            assertEquals("/clients/orders/settings", failure.pointer());
            assertNull(failure.getCause());
            assertEquals(2, validation.code());
            assertTrue(validation.out().isEmpty());
            assertEquals(failure.getMessage(), validation.err().strip());
            assertFalse(validation.err().contains("dummy-canary"));
            assertFalse(failure.getMessage().contains("Provider failed for"));
        }

        assertEquals(6, validations.get());
        assertEquals(0, opens.get());
    }

    @Test
    void reportsStopArgumentUnknownRunAndIoErrorsSeparately() throws Exception {
        var launcher = new Launcher(new ScenarioRegistry(List.of()), new Bootstrap(new Runner(), ProviderCatalog.of()));
        var path = temp.resolve("private");
        var id = UUID.randomUUID().toString();
        assertEquals(2, invoke(launcher, "stop", "1-1-1-1-1", "--state-dir", path.toString()).code());
        var unknownRun = invoke(launcher, "stop", id, "--state-dir", path.toString());
        assertEquals(2, unknownRun.code(), () -> "Unknown run: " + unknownRun);
        assertFalse(Files.exists(path));
        Files.createFile(path);
        assertEquals(3, invoke(launcher, "stop", id, "--state-dir", path.toString()).code());
    }

    private record UnopenedProvider(AtomicInteger calls) implements ProtocolProvider<String, String> {
        @Override
        public String id() {
            return "http";
        }

        @Override
        public Class<String> clientType() {
            calls.incrementAndGet();
            return String.class;
        }

        @Override
        public Class<String> settingsType() {
            return String.class;
        }

        @Override
        public TransportScope<String, String> openTransport() {
            calls.incrementAndGet();
            return fail("No transport may open");
        }
    }

    private record FailingProvider(String url, boolean rejected, AtomicInteger validations, AtomicInteger opens)
            implements
                ProtocolProvider<HttpClient, HttpClientSettings> {
        @Override
        public String id() {
            return "http";
        }

        @Override
        public Class<HttpClient> clientType() {
            return HttpClient.class;
        }

        @Override
        public Class<HttpClientSettings> settingsType() {
            return HttpClientSettings.class;
        }

        @Override
        public void validate(HttpClientSettings settings) {
            validations.incrementAndGet();
            assertEquals(url, settings.baseUrl().toString());

            var message = "Provider failed for " + settings.baseUrl();
            throw rejected ? new IllegalArgumentException(message) : new IllegalStateException(message);
        }

        @Override
        public TransportScope<HttpClient, HttpClientSettings> openTransport() {
            opens.incrementAndGet();
            return fail("Preflight failure must prevent transport opening");
        }
    }

    private static Output invoke(Launcher launcher, String... args) {
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        var code = launcher.execute(args, new PrintStream(out), new PrintStream(err));
        return new Output(code, out.toString(), err.toString());
    }

    private record Output(int code, String out, String err) {
    }
}
