package io.blaster.http.netty.internal.transport;

import io.blaster.http.netty.NettyHttpSettings;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import static io.blaster.http.netty.internal.transport.ResponseReaderTest.failure;
import static io.blaster.http.netty.internal.transport.ResponseReaderTest.input;
import static io.blaster.http.transport.TransportFailure.Reason.*;
import static org.junit.jupiter.api.Assertions.*;

class ResponseLimitTest {
    private static final int DEFAULT_BODY_LIMIT = new NettyHttpSettings().maxResponseBodyBytes();
    @Test
    void acceptsExactlyTheLimitAndRejectsAnOversizedDeclaration() {
        var reader = new ResponseReader();
        var channel = new EmbeddedChannel(ResponseReader.codec(), reader);
        try {
            input(channel, "HTTP/1.1 200 OK\r\nContent-Length: " + DEFAULT_BODY_LIMIT + "\r\n\r\n");
            var buffer = Unpooled.buffer(DEFAULT_BODY_LIMIT).writeZero(DEFAULT_BODY_LIMIT);
            channel.writeInbound(buffer);
            assertEquals(200, reader.result.join().status());
            assertEquals(0, buffer.refCnt());
        } finally {
            channel.finishAndReleaseAll();
        }

        var oversized = new ResponseReader();
        var rejected = new EmbeddedChannel(ResponseReader.codec(), oversized);
        try {
            input(rejected, "HTTP/1.1 200 OK\r\nContent-Length: " + (DEFAULT_BODY_LIMIT + 1) + "\r\n\r\n");
            assertEquals(RESPONSE_TOO_LARGE, failure(oversized).reason());
            assertFalse(rejected.isActive());
        } finally {
            rejected.finishAndReleaseAll();
        }
    }

    @Test
    void rejectsOversizedContentWhileReadingAnEofDelimitedResponse() {
        var reader = new ResponseReader();
        var channel = new EmbeddedChannel(ResponseReader.codec(), reader);
        try {
            input(channel, "HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n");
            var exact = Unpooled.buffer(DEFAULT_BODY_LIMIT).writeZero(DEFAULT_BODY_LIMIT);
            channel.writeInbound(exact);
            assertFalse(reader.result.isDone());
            var excess = Unpooled.buffer(1).writeByte(0);
            channel.writeInbound(excess);
            assertEquals(RESPONSE_TOO_LARGE, failure(reader).reason());
            assertEquals(0, exact.refCnt());
            assertEquals(0, excess.refCnt());
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
