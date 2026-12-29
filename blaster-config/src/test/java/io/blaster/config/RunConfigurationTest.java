package io.blaster.config;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.bootstrap.ClientSpec;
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

class RunConfigurationTest {
    @Test
    void bindsJavaHttpDefaultsOnlyAfterValidation(@TempDir Path temp) throws Exception {
        var registry = new ScenarioRegistry(List.of(new ScenarioPlan("create-and-confirm", context -> fail())));
        var provider = new ProtocolProvider<HttpClient, HttpClientSettings>() {
            public String id() {
                return "http";
            }
            public Class<HttpClient> clientType() {
                return HttpClient.class;
            }
            public Class<HttpClientSettings> settingsType() {
                return HttpClientSettings.class;
            }
            public TransportScope<HttpClient, HttpClientSettings> openTransport() {
                return fail("Preflight must not open");
            }
        };
        var file = temp.resolve("run.yaml");
        var yaml = RunYamlTest.VALID + "clients:\n  'orders/~': {protocol: http, baseUrl: 'http://localhost:8080'}\n";
        Files.writeString(file, yaml);
        var bootstrap = new Bootstrap(new Runner(), ProviderCatalog.of(provider));
        var prepared = RunConfiguration.prepare(file, registry, bootstrap);
        assertEquals(new HttpClientSettings(URI.create("http://localhost:8080")),
                prepared.clients().getFirst().settings());

        var missing = new Bootstrap(new Runner(), ProviderCatalog.of());
        var absent = assertThrows(ConfigException.class, () -> RunConfiguration.prepare(file, registry, missing));
        assertEquals("/clients/orders~1~0/protocol", absent.pointer());

        Files.writeString(file, yaml.replace("http://localhost:8080", "file:///tmp/secret"));
        var domain = assertThrows(ConfigException.class, () -> RunConfiguration.prepare(file, registry, bootstrap));
        assertEquals("/clients/orders~1~0/baseUrl", domain.pointer());
        assertFalse(domain.getMessage().contains("secret"));
    }

    @Test
    void reportsTheMissingRequiredHttpSettingAtItsFullPath(@TempDir Path temp) throws Exception {
        var registry = new ScenarioRegistry(List.of(new ScenarioPlan("create-and-confirm", context -> fail())));
        var file = Files.writeString(temp.resolve("run.yaml"),
                RunYamlTest.VALID + "clients: {orders: {protocol: http, settings: {}}}\n");
        var bootstrap = new Bootstrap(new Runner(), ProviderCatalog.of());

        var failure = assertThrows(ConfigException.class, () -> RunConfiguration.prepare(file, registry, bootstrap));

        assertEquals("/clients/orders/settings/baseUrl", failure.pointer());
        assertEquals(ConfigException.Kind.SEMANTIC, failure.kind());
    }

    @Test
    void mapsSettingsAndRejectsUnknownOrMistypedFieldsWithoutOpening(@TempDir Path temp) throws Exception {
        var registry = new ScenarioRegistry(List.of(new ScenarioPlan("create-and-confirm", context -> fail())));
        var provider = new ProtocolProvider<String, Integer>() {
            public String id() {
                return "control";
            }

            public Class<String> clientType() {
                return String.class;
            }

            public Class<Integer> settingsType() {
                return Integer.class;
            }

            public TransportScope<String, Integer> openTransport() {
                return fail("Preflight must not open");
            }
        };
        var registryBootstrap = new Bootstrap(new Runner(), ProviderCatalog.of(provider));
        var file = temp.resolve("run.yaml");
        var prefix = RunYamlTest.VALID + "clients:\n  orders: {protocol: control, settings: ";
        Files.writeString(file, prefix + "{limit: 42}}\n");
        var prepared = RunConfiguration.prepare(file, registry, registryBootstrap);
        assertEquals(List.of(new ClientSpec<>("orders", "control", String.class, 42)), prepared.clients());

        for (var entry : List.of("{limit: '${URL}'}", "{limit: 42, extra: '${URL}'}")) {
            Files.writeString(file, prefix + entry + "}\n");
            var invalid = assertThrows(ConfigException.class,
                    () -> RunConfiguration.prepare(file, registry, registryBootstrap, key -> "private-secret"));
            assertEquals("/clients/orders/settings/" + (entry.contains("extra") ? "extra" : "limit"),
                    invalid.pointer());
            assertFalse(invalid.getMessage().contains("private-secret"));
        }
    }
}
