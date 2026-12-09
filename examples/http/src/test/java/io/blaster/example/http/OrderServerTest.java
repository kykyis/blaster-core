package io.blaster.example.http;

import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import static io.blaster.example.http.OrderServer.Mode.SUCCESS;
import static io.blaster.example.http.OrderServer.Mode.TIMEOUT_RECOVERY;
import static org.junit.jupiter.api.Assertions.*;

class OrderServerTest {
    @Test
    void isolatesPortsAndRequestLogsForSimultaneousServers() throws Exception {
        try (var first = new OrderServer(SUCCESS);
                var second = new OrderServer(SUCCESS);
                var create = post(first, "/orders");
                var confirm = post(second, "/orders/demo-order/confirm")) {
            assertNotEquals(first.baseUrl().getPort(), second.baseUrl().getPort());
            assertTrue(response(create).startsWith("HTTP/1.1 201"));
            assertTrue(response(confirm).startsWith("HTTP/1.1 204"));
            assertEquals(List.of(new OrderServer.Request("POST", "/orders")), first.requests());
            assertEquals(List.of(new OrderServer.Request("POST", "/orders/demo-order/confirm")), second.requests());
        }
    }

    @Test
    void closingReleasesTheHeldResponseAndTerminatesTheExecutor() throws Exception {
        var server = new OrderServer(TIMEOUT_RECOVERY);
        try (server; var client = post(server, "/orders")) {
            assertTrue(server.awaitCreate(Duration.ofSeconds(5)));
            assertEquals(List.of(new OrderServer.Request("POST", "/orders")), server.requests());
            server.close();
            assertTrue(server.executorTerminated());
        }
    }

    private static Socket post(OrderServer server, String path) throws Exception {
        var socket = new Socket("127.0.0.1", server.baseUrl().getPort());
        try {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(("POST " + path + " HTTP/1.1\r\nHost: localhost\r\n"
                    + "Content-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            return socket;
        } catch (Exception failure) {
            socket.close();
            throw failure;
        }
    }

    private static String response(Socket socket) throws Exception {
        return new String(socket.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
    }
}
