package io.blaster.http.netty.internal.client;

import java.util.List;
import java.util.concurrent.TimeUnit;

import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpTransport;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class QueryAndHeadersTest {
    @Test
    void sendsExactQueryBytesRepeatedHeadersAndAnOriginHost() throws Exception {
        try (var client = new NettyHttpTransport(); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var request = HttpRequestSpec.get(Loopback.uri(server, "/a%2Fb?old=%2F"))
                    .query("p", "a b+").query("p", "é").query("empty", "")
                    .header("X-Key", "first").header("X-Key", "second")
                    .header("Connection", "close").build();
            var sent = client.exchange(request, ExchangeContext.unbounded());
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                var wire = Loopback.request(socket);
                assertEquals("GET /a%2Fb?old=%2F&p=a%20b%2B&p=%C3%A9&empty= HTTP/1.1", wire.getFirst());
                assertEquals(List.of("X-Key: first", "X-Key: second"),
                        wire.stream().filter(line -> line.startsWith("X-Key:")).toList());
                assertTrue(wire.stream()
                        .anyMatch(line -> line.equalsIgnoreCase("Host: " + request.origin().hostHeader())));
                assertTrue(wire.stream().anyMatch(line -> line.equalsIgnoreCase("Accept-Encoding: identity")));
                assertTrue(wire.stream().anyMatch(line -> line.equalsIgnoreCase("Connection: close")));
                Loopback.send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
                assertInstanceOf(ExchangeResult.Success.class,
                        sent.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
            }
        }
    }
}
