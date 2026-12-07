package io.blaster.http.response;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;


import org.junit.jupiter.api.Test;

import static io.blaster.http.HttpFixtures.raw;
import static io.blaster.http.response.ResponseException.Phase.DECODE_JSON;
import static io.blaster.http.response.ResponseException.Reason.*;
import static org.junit.jupiter.api.Assertions.*;

class JsonDecoderTest {
    @Test
    void acceptsScalarsNullAndOneInitialBomAndUsesExactDecimalNumbers() {
        assertEquals("value", JsonDecoder.decode(raw("\"value\"")).stringValue());
        assertTrue(JsonDecoder.decode(raw("null")).isNull());
        assertTrue(JsonDecoder.decode(raw("\uFEFFtrue")).booleanValue());
        var decimal = "1.000000000000000000001";
        assertEquals(new BigDecimal(decimal), JsonDecoder.decode(raw(decimal)).decimalValue());

        var raw = raw("\"é\"".getBytes(StandardCharsets.UTF_8),
                Map.of("Content-Type", List.of("application/json; charset=UTF-16")));
        assertEquals("é", JsonDecoder.decode(raw).stringValue());
    }

    @Test
    void distinguishesEmptyBodiesFromInvalidJson() {
        for (String body : List.of("", " \t\r\n", "\uFEFF")) {
            assertFailure(raw(body), EMPTY_JSON_BODY);
        }
        for (String body : List.of("1 2", "true false", "{} trailing", "{\"a\":1,\"a\":2}",
                "\uFEFF\uFEFF{}", " \uFEFF{}")) {
            assertFailure(raw(body), INVALID_JSON);
        }
        assertFailure(raw(new byte[] {'"', (byte) 0xff, '"'}, Map.of()), INVALID_JSON);
        assertFailure(raw("true".getBytes(StandardCharsets.UTF_16), Map.of()), INVALID_JSON);
    }

    @Test
    void checksContentEncodingBeforeReadingNonEmptyBodies() {
        var gzip = Map.of("Content-Encoding", List.of("gzip"));
        assertFailure(raw(new byte[0], gzip), EMPTY_JSON_BODY);
        assertFailure(raw(new byte[] {1}, gzip), UNSUPPORTED_CONTENT_ENCODING);
    }

    private static void assertFailure(RawResponse response, ResponseException.Reason reason) {
        var failure = assertThrows(ResponseException.class, () -> JsonDecoder.decode(response));
        assertEquals(reason, failure.reason());
        assertEquals(DECODE_JSON, failure.phase());
    }
}
