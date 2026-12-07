package io.blaster.http.response;

import java.net.http.HttpHeaders;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;


import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RawResponseTest {
    @Test
    void snapshotsOnlyTheRemainingBytesAndPreservesTheBuffer() {
        byte[] source = {0, 1, 2, 3};
        var buffer = ByteBuffer.wrap(source).position(1).limit(3);
        buffer.mark();
        var response = RawResponse.copyOf(201, headers(), buffer);
        assertEquals(1, buffer.position());
        assertEquals(3, buffer.limit());
        assertDoesNotThrow(buffer::reset);

        source[1] = 9;
        var copy = response.bodyBytes();
        copy[1] = 9;
        assertArrayEquals(new byte[] {1, 2}, response.bodyBytes());
        assertEquals(201, response.status());
    }

    @Test
    void acceptsDirectReadOnlyBuffersAndPreservesRepeatedHeaders() {
        var source = ByteBuffer.allocateDirect(2).put((byte) 7).put((byte) 8).flip().asReadOnlyBuffer();
        var headers = headers();
        var raw = RawResponse.copyOf(404, headers, source);
        var typed = Response.of(raw.status(), raw.headers(), "missing");

        assertEquals(0, source.position());
        assertArrayEquals(new byte[] {7, 8}, raw.bodyBytes());
        assertEquals(List.of("a=1", "b=2"), raw.headers().allValues("SET-cookie"));
        assertEquals("a=1", typed.headers().firstValue("set-cookie").orElseThrow());
        assertSame(headers, typed.headers());
        assertEquals(404, typed.status());
        assertEquals("missing", typed.body());
    }

    private static HttpHeaders headers() {
        return HttpHeaders.of(Map.of("Set-Cookie", List.of("a=1", "b=2")), (name, value) -> true);
    }
}
