package io.blaster.http.netty.internal.client;

import java.util.concurrent.TimeUnit;

import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpTransport;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.AttemptCounter;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class KeepAliveTest {
    @Test
    void reusesOneSocketThenOpensANewOneAfterCloseOrEof() throws Exception {
        try (var transport = new NettyHttpTransport(); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var request = HttpRequestSpec.get(Loopback.uri(server, "/")).build();
            var attempts = new AttemptCounter();
            var context = new ExchangeContext(java.util.Optional.empty(), System::nanoTime, attempts);
            var first = transport.exchange(request, context);
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                assertEquals("GET / HTTP/1.1", Loopback.request(socket).getFirst());
                Loopback.send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
                assertInstanceOf(ExchangeResult.Success.class,
                        first.result().toCompletableFuture().get(5, TimeUnit.SECONDS));

                var second = transport.exchange(request, context);
                assertEquals("GET / HTTP/1.1", Loopback.request(socket).getFirst());
                Loopback.send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
                assertInstanceOf(ExchangeResult.Success.class,
                        second.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertEquals(-1, socket.getInputStream().read());
            }

            var third = transport.exchange(request, context);
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                Loopback.request(socket);
                Loopback.send(socket, "HTTP/1.1 200 OK\r\n\r\neof");
                socket.shutdownOutput();
                var result = assertInstanceOf(ExchangeResult.Success.class,
                        third.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertEquals("eof", result.response().asText().body());
            }

            var fourth = transport.exchange(request, context);
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                Loopback.request(socket);
                Loopback.send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
                assertInstanceOf(ExchangeResult.Success.class,
                        fourth.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
            }
            assertEquals(4, attempts.count());
        }
    }
}
