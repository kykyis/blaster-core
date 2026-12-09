package io.blaster.example.http;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.cli.Launcher;
import io.blaster.config.ScenarioRegistry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class OrderCliTest {
    @Test
    void runsTheRegisteredOrderChainFromYamlUsingThePackagedProvider(@TempDir Path temp) throws Exception {
        try (var server = new OrderServer(OrderServer.Mode.SUCCESS)) {
            var file = config(temp, server);
            var launcher = new Launcher(
                    new ScenarioRegistry(List.of(OrderScenario.plan("create-and-confirm", "orders"))),
                    new Bootstrap());
            var out = new ByteArrayOutputStream();
            var err = new ByteArrayOutputStream();
            assertEquals(0,
                    launcher.execute(new String[]{"run", file.toString()}, new PrintStream(out), new PrintStream(err)),
                    err.toString());
            assertTrue(out.toString().contains("Run status=COMPLETED"), out.toString());
            assertTrue(out.toString().contains("ACTION \"confirmOrder\""), out.toString());
            assertTrue(server.requests().size() >= 2);
            for (int i = 0; i < server.requests().size(); i += 2) {
                assertEquals(new OrderServer.Request("POST", "/orders"), server.requests().get(i));
                assertEquals(new OrderServer.Request("POST", "/orders/demo-order/confirm"),
                        server.requests().get(i + 1));
            }
        }
    }

    static Path config(Path directory, OrderServer server) throws Exception {
        return Files.writeString(directory.resolve("orders.yaml"), """
                schemaVersion: 1
                maxActiveUsers: 1
                scenarios:
                  - name: orders
                    scenario: create-and-confirm
                    model: {type: closed, vus: 1, duration: 750ms}
                clients:
                  orders: {protocol: http, baseUrl: '%s'}
                """.formatted(server.baseUrl()));
    }
}
