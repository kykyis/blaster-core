package io.blaster.http.response;

import java.net.http.HttpHeaders;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;


import org.junit.jupiter.api.Test;

import static io.blaster.http.response.ResponseException.Phase.DECODE_TEXT;
import static io.blaster.http.response.ResponseException.Reason.*;
import static org.junit.jupiter.api.Assertions.*;

class TextResponseTest {
    @Test
    void honorsTheFirstContentTypeAndPreservesMetadata() {
        var raw = response(new byte[] {(byte) 0xe9}, Map.of(
                "Content-Type", List.of("text/plain; note=\"contains;semicolon\"; CHARSET=\"ISO-8859-1\"",
                        "text/plain; charset=UTF-8"),
                "Content-Encoding", List.of("identity, IDENTITY")));
        var text = raw.asText();
        assertEquals("é", text.body());
        assertEquals(404, text.status());
        assertSame(raw.headers(), text.headers());
    }

    @Test
    void usesAnExplicitCharsetEvenIfTheHeaderIsInvalid() {
        var raw = response(new byte[] {(byte) 0xe9}, Map.of("Content-Type", List.of("text/plain; charset=")));
        assertEquals("é", raw.asText(StandardCharsets.ISO_8859_1).body());
        assertEquals(INVALID_CHARSET, assertThrows(ResponseException.class, raw::asText).reason());
    }

    @Test
    void rejectsMalformedEmptyUnknownAndRepeatedCharsets() {
        for (String parameters : List.of("charset", "charset=", "charset=\"\"", "charset=\"UTF-8",
                "charset=\"UTF-8\"junk", "charset=bogus", "charset=UTF-8; CHARSET=UTF-8")) {
            var raw = response(new byte[0], Map.of("Content-Type", List.of("text/plain; " + parameters)));
            var exception = assertThrows(ResponseException.class, raw::asText, parameters);
            assertEquals(INVALID_CHARSET, exception.reason());
            assertEquals(DECODE_TEXT, exception.phase());
        }
    }

    @Test
    void usesStrictUtf8ByDefaultAndSkipsTheEncodingCheckForEmptyBodies() {
        assertEquals("é", response("é".getBytes(StandardCharsets.UTF_8), Map.of()).asText().body());
        assertEquals(INVALID_TEXT, assertThrows(ResponseException.class,
                response(new byte[] {(byte) 0xff}, Map.of())::asText).reason());

        var compressed = Map.of("Content-Encoding", List.of("gzip"));
        assertEquals("", response(new byte[0], compressed).asText().body());
        var raw = response(new byte[] {1}, compressed);
        assertEquals(404, raw.status());
        assertEquals(UNSUPPORTED_CONTENT_ENCODING, assertThrows(ResponseException.class, raw::asText).reason());
    }

    private static RawResponse response(byte[] bytes, Map<String, List<String>> headers) {
        return RawResponse.copyOf(404, HttpHeaders.of(headers, (name, value) -> true), ByteBuffer.wrap(bytes));
    }
}
