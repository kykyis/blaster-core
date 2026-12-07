package io.blaster.http.response;

import java.util.List;


import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import static io.blaster.http.HttpFixtures.raw;
import static io.blaster.http.response.JsonExtraction.DetailReason.*;
import static io.blaster.http.response.JsonPointer.jsonPointer;
import static io.blaster.http.response.ResponseException.Phase.DECODE_JSON;
import static io.blaster.http.response.ResponseException.Reason.INVALID_JSON;
import static org.junit.jupiter.api.Assertions.*;

class JsonExtractionFallbackTest {
    @Test
    void appliesFallbackOnlyToMissingValuesIncludingExplicitJavaNull() {
        var raw = raw("{\"order\":\"\"}");
        var required = jsonPointer("/missing").extract(String.class);
        var fallback = required.orElse("fallback-order");
        var explicitNull = required.orElse(null);

        assertEquals(MISSING, assertThrows(ResponseException.class, () -> required.read(raw))
                .extractionDetail().reason());
        assertEquals("fallback-order", fallback.read(raw));
        assertNull(explicitNull.read(raw));
        assertEquals("", jsonPointer("/order").extract(String.class).orElse("fallback-order").read(raw));
    }

    @Test
    void propagatesInvalidJsonNullWrongTypeOverflowAndPathMismatch() {
        var malformed = assertThrows(ResponseException.class,
                () -> jsonPointer("/missing").extract(Integer.class).orElse(1).read(raw("{")));
        assertEquals(INVALID_JSON, malformed.reason());
        assertEquals(DECODE_JSON, malformed.phase());

        var raw = raw("{\"none\":null,\"wrong\":\"1\",\"huge\":2147483648,\"scalar\":1}");
        var paths = List.of("/none", "/wrong", "/huge", "/scalar/child");
        var reasons = List.of(NULL_VALUE, TYPE_MISMATCH, OUT_OF_RANGE, PATH_TYPE_MISMATCH);
        for (int i = 0; i < paths.size(); i++) {
            var extraction = jsonPointer(paths.get(i)).extract(Integer.class).orElse(1);
            var failure = assertThrows(ResponseException.class, () -> extraction.read(raw));
            assertEquals(reasons.get(i), failure.extractionDetail().reason());
        }
    }

    @Test
    void copiesFallbackNodesAndPreservesJsonNullWhenTheNodeIsFound() {
        var alternate = (ObjectNode) raw("{\"id\":1}").asJson().body();
        var extraction = jsonPointer("/missing").extract(JsonNode.class).orElse(alternate);
        alternate.put("id", 2);
        var absent = raw("{}");
        ((ObjectNode) extraction.read(absent)).put("id", 3);
        assertEquals(1, extraction.read(absent).get("id").intValue());
        assertTrue(extraction.read(raw("{\"missing\":null}")).isNull());
    }
}
