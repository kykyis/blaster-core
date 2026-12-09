package io.blaster.http.netty.internal.client;

import java.util.List;
import java.util.concurrent.TimeUnit;

import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.http.client.HttpClient;
import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpTransport;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HttpRunHistoryTest {
    @Test
    void boundedRunHistoryDropsBodiesFromRepeatedLoopbackResponses() throws Exception {
        try (var transport = new NettyHttpTransport(); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            String text = "x".repeat(64 * 1024);
            var action = new HttpClient(transport).get(Loopback.uri(server, "/body")).send().asText()
                    .check("length", response -> response.body().length() == text.length()
                            ? io.blaster.api.check.CheckResult.pass()
                            : io.blaster.api.check.CheckResult.fail());
            var scenario = new ScenarioPlan("http", context -> action);
            var settings = new RunSettings("http", 1, 1, new IterationPolicy(100, null));
            var handle = new Runner().start(new RunPlan(List.of(scenario), settings));
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                for (int i = 0; i < 100; i++) {
                    Loopback.request(socket);
                    Loopback.send(socket, "HTTP/1.1 200 OK\r\nContent-Length: " + text.length() + "\r\n\r\n" + text);
                }
                var result = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertEquals(100, result.actionCounts().succeeded());
                assertEquals(32, result.actions().size());
                assertTrue(result.actions().stream().noneMatch(sample -> sample.outcome().hasValue()));
                assertEquals(16, result.users().get(1L).iterations().size());
            }
        }
    }
}
