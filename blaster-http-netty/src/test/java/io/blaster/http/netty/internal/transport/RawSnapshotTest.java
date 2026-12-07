package io.blaster.http.netty.internal.transport;

import java.nio.charset.StandardCharsets;
import java.util.List;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import static io.blaster.http.netty.internal.transport.ResponseReaderTest.failure;
import static io.blaster.http.netty.internal.transport.ResponseReaderTest.input;
import static io.blaster.http.transport.TransportFailure.Reason.RESPONSE_INCOMPLETE;
import static org.junit.jupiter.api.Assertions.*;

class RawSnapshotTest {
    @Test
    void copiesEncodedBodyAndRepeatedHeadersBeforeReleasingBuffers() {
        var reader = new ResponseReader();
        var channel = new EmbeddedChannel(ResponseReader.codec(), reader);
        input(channel, "HTTP/1.1 200 OK\r\nContent-Length: 3\r\nContent-Encoding: gzip\r\n"
                + "Set-Cookie: a=1\r\nsEt-CoOkIe: b=2\r\n\r\n");
        byte[] gzipPrefix = {31, (byte) 139, 8};
        var bytes = Unpooled.wrappedBuffer(gzipPrefix);
        channel.writeInbound(bytes);
        channel.finishAndReleaseAll();

        assertEquals(0, bytes.refCnt());
        var raw = reader.result.join();
        assertArrayEquals(gzipPrefix, raw.bodyBytes());
        assertEquals(List.of("a=1", "b=2"), raw.headers().allValues("SET-cookie"));
        assertEquals("gzip", raw.headers().firstValue("Content-Encoding").orElseThrow());
    }

    @Test
    void dropsPartialBodiesAndReleasesInputOnFailure() {
        var reader = new ResponseReader();
        var channel = new EmbeddedChannel(ResponseReader.codec(), reader);
        var bytes = Unpooled.copiedBuffer("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nab",
                StandardCharsets.US_ASCII);
        channel.writeInbound(bytes);
        channel.finishAndReleaseAll();

        assertEquals(0, bytes.refCnt());
        assertEquals(RESPONSE_INCOMPLETE, failure(reader).reason());
    }
}
