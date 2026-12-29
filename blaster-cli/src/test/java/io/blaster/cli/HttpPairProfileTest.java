package io.blaster.cli;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.bootstrap.ClientSpec;
import io.blaster.config.RunConfiguration;
import io.blaster.http.client.HttpClient;
import io.blaster.http.client.HttpClientSettings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class HttpPairProfileTest {
    @TempDir
    Path temp;

    @Test
    void namedHttpClientsMatchJava() throws Exception {
        var primary = URI.create("http://localhost:8080");
        var secondary = URI.create("http://localhost:8081");
        var file = Files.writeString(temp.resolve("run.yaml"), """
                    schemaVersion: 1
                    maxActiveUsers: 2
                    clients:
                      orders: {protocol: http, baseUrl: '${PRIMARY_URL}'}
                      secondary: {protocol: http, settings: {baseUrl: '${SECONDARY_URL}'}}
                    scenarios:
                      - name: primary
                        scenario: create-and-confirm
                        model: {type: closed, vus: 1, duration: 150ms}
                      - name: secondary
                        scenario: create-and-confirm-secondary
                        model: {type: closed, vus: 1, duration: 150ms}
                    """);
        var bootstrap = new Bootstrap();
        var scenarios = OrderApplication.scenarios();
        var environment = Map.of("PRIMARY_URL", primary.toString(), "SECONDARY_URL", secondary.toString());
        var prepared = RunConfiguration.prepare(file, scenarios, bootstrap, environment::get);

        var javaClients = List.of(
                new ClientSpec<>("orders", "http", HttpClient.class, new HttpClientSettings(primary)),
                new ClientSpec<>("secondary", "http", HttpClient.class, new HttpClientSettings(secondary)));
        assertEquals(bootstrap.preflight(prepared.plan(), javaClients).clients(), prepared.clients());
    }

    @Test
    void unknownProviderStopsBeforeRunning() throws Exception {
        var file = Files.writeString(temp.resolve("unknown.yaml"), """
                schemaVersion: 1
                maxActiveUsers: 1
                clients:
                  orders: {protocol: missing, settings: {baseUrl: 'http://localhost:8080'}}
                scenarios:
                  - name: primary
                    scenario: create-and-confirm
                    model: {type: closed, vus: 1, duration: 100ms}
                """);
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        var launcher = new Launcher(OrderApplication.scenarios(), new Bootstrap());
        var code = launcher.execute(new String[]{"run", file.toString()}, new PrintStream(out), new PrintStream(err));

        assertEquals(2, code);
        assertTrue(out.toString().isEmpty());
        assertTrue(err.toString().contains("/clients/orders/protocol"));
    }
}
