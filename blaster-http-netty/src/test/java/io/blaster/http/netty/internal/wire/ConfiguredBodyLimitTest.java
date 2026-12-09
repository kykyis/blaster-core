package io.blaster.http.netty.internal.wire;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.NettyHttpTransport;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import static io.blaster.http.netty.internal.wire.ResponseReaderTest.failure;
import static io.blaster.http.netty.internal.wire.ResponseReaderTest.input;
import static org.junit.jupiter.api.Assertions.*;

class ConfiguredBodyLimitTest {
    @Test
    void returnsDeclaredAndObservedLengthsAndReleasesReadBuffers() {
        var declared = new ResponseReader(2);
        var first = new EmbeddedChannel(ResponseReader.codec(), declared);
        try {
            input(first, "HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\n");
            assertEquals(new TransportFailure.BodyLimit(2, 3L, null), failure(declared).bodyLimit());
            assertFalse(first.isActive());
        } finally {
            first.finishAndReleaseAll();
        }

        var observed = new ResponseReader(2);
        var chunked = new EmbeddedChannel(ResponseReader.codec(), observed);
        try {
            input(chunked, "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nab\r\n");
            assertFalse(observed.result.isDone());
            var excess = Unpooled.copiedBuffer("1\r\nc\r\n", java.nio.charset.StandardCharsets.US_ASCII);
            chunked.writeInbound(excess);
            assertEquals(new TransportFailure.BodyLimit(2, null, 3L), failure(observed).bodyLimit());
            assertEquals(0, excess.refCnt());
            assertFalse(chunked.isActive());
        } finally {
            chunked.finishAndReleaseAll();
        }
    }

    @Test
    void usesTheClientLimitOnTheWireAndDoesNotCount304Metadata() throws Exception {
        var settings = new NettyHttpSettings(Duration.ofSeconds(1), Duration.ofSeconds(5),
                4, 64, null, Duration.ofSeconds(3), 2);
        try (var transport = new NettyHttpTransport(settings); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var request = HttpRequestSpec.get(Loopback.uri(server, "/")).header("Connection", "close").build();
            String[] responses = {
                    "200 OK\r\nContent-Length: 3\r\n\r\n",
                    "200 OK\r\nContent-Length: 2\r\n\r\nab",
                    "304 Not Modified\r\nContent-Length: 10000000\r\n\r\n"
            };
            for (int i = 0; i < responses.length; i++) {
                var exchange = transport.exchange(request, ExchangeContext.unbounded());
                try (var socket = server.accept()) {
                    socket.setSoTimeout(5000);
                    Loopback.request(socket);
                    Loopback.send(socket, "HTTP/1.1 " + responses[i]);
                    var outcome = exchange.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
                    if (i == 0) {
                        var failure = assertInstanceOf(ExchangeResult.Failed.class, outcome).failure();
                        assertEquals(TransportFailure.Reason.RESPONSE_TOO_LARGE, failure.reason());
                        assertEquals(new TransportFailure.BodyLimit(2, 3L, null), failure.bodyLimit());
                    } else {
                        var response = assertInstanceOf(ExchangeResult.Success.class, outcome).response();
                        assertEquals(i == 1 ? 2 : 0, response.bodyBytes().length);
                    }
                    assertEquals(-1, socket.getInputStream().read());
                }
            }
        }
        assertThrows(IllegalArgumentException.class, () -> new NettyHttpSettings(Duration.ofSeconds(1),
                Duration.ofSeconds(5), 4, 64, null, Duration.ofSeconds(3), 0));
    }
}
