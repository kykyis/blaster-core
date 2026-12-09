package io.blaster.http.netty.internal.client;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.http.client.HttpClient;
import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpTransport;
import io.blaster.http.response.Response;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HttpActionTest {
    @Test
    void returnsRedirectMetadataWithoutFollowingIt() throws Exception {
        try (var transport = new NettyHttpTransport(); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var calls = new AtomicInteger();
            var client = new HttpClient((request, context) -> {
                assertTrue(Thread.currentThread().isVirtual());
                calls.incrementAndGet();
                return transport.exchange(request, context);
            });
            var action = client.get(Loopback.uri(server, "/redirect")).send().asText();
            assertEquals(0, calls.get());
            var scenario = new ScenarioPlan("http", user -> action);
            var handle = new Runner().start(new RunPlan(List.of(scenario),
                    new RunSettings("http", 1).withHistory(io.blaster.core.run.plan.HistorySettings.debug(1, 0))));

            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                assertEquals("GET /redirect HTTP/1.1", Loopback.request(socket).getFirst());
                Loopback.send(socket, "HTTP/1.1 302 Found\r\nLocation: /next\r\nContent-Length: 2\r\n\r\nok");
                var run = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
                var result = assertInstanceOf(Response.class, run.actions().getFirst().outcome().value());
                assertEquals(302, result.status());
                assertEquals("/next", result.headers().firstValue("Location").orElseThrow());
                assertEquals("ok", result.body());
                assertEquals(1, calls.get());
            }
        }
    }
}
