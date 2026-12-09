package io.blaster.config;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import io.blaster.bootstrap.Bootstrap;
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
}
