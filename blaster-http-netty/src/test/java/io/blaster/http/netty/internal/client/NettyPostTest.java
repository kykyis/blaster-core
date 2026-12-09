package io.blaster.http.netty.internal.client;

import java.util.List;
import java.util.concurrent.TimeUnit;

import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.http.client.HttpClient;
import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpTransport;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NettyPostTest {
    @Test
    void sendsByteExactPostBodiesIncludingEmptyBodies() throws Exception {
        for (byte[] bytes : new byte[][]{{0, 127, (byte) 255}, {}}) {
            try (var transport = new NettyHttpTransport(); var server = Loopback.listen()) {
                server.setSoTimeout(5000);
                var input = bytes.clone();
                var action = new HttpClient(transport).post(Loopback.uri(server, "/echo"))
                        .body(input).send().asText();
                java.util.Arrays.fill(input, (byte) 42);
                var scenario = new ScenarioPlan("post", user -> action);
                var run = new Runner().start(new RunPlan(List.of(scenario), new RunSettings("post", 2)));

                for (int i = 0; i < 2; i++) {
                    try (var socket = server.accept()) {
                        socket.setSoTimeout(5000);
                        var request = Loopback.request(socket);
                        assertEquals("POST /echo HTTP/1.1", request.getFirst());
                        assertTrue(request.stream()
                                .anyMatch(line -> line.equalsIgnoreCase("Content-Length: " + bytes.length)));
                        assertArrayEquals(bytes, socket.getInputStream().readNBytes(bytes.length));
                        Loopback.send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
                    }
                }
                var result = run.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertEquals(2, result.actions().size());
                assertEquals(2, result.actionCounts().succeeded());
            }
        }
    }
}
