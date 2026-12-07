package io.blaster.http.response;


import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import static io.blaster.http.HttpFixtures.raw;
import static io.blaster.http.response.JsonExtraction.DetailReason.*;
import static io.blaster.http.response.JsonPointer.jsonPointer;
import static io.blaster.http.response.ResponseException.Phase.EXTRACT;
import static io.blaster.http.response.ResponseException.Reason.CANNOT_EXTRACT_DATA;
import static org.junit.jupiter.api.Assertions.*;

class JsonExtractionTest {
    private final RawResponse response = raw("""
            {"empty":"","confirmed":true,"zero":0,"minInt":-2147483648,"maxInt":2147483647,
             "largeInt":2147483648,"minLong":-9223372036854775808,"maxLong":9223372036854775807,
             "largeLong":9223372036854775808,"lowLong":-9223372036854775809,
             "fraction":1.0,"numericText":"1","null":null,"object":{"id":1},"array":[1]}
            """);

    @Test
    void extractsStringsBooleansAndExactIntegerBoundaries() {
        assertEquals("", jsonPointer("/empty").extract(String.class).read(response));
        assertEquals(true, jsonPointer("/confirmed").extract(Boolean.class).read(response));
        assertEquals(0, jsonPointer("/zero").extract(Integer.class).read(response));
        assertEquals(Integer.MIN_VALUE, jsonPointer("/minInt").extract(Integer.class).read(response));
        assertEquals(Integer.MAX_VALUE, jsonPointer("/maxInt").extract(Integer.class).read(response));
        assertEquals(Long.MIN_VALUE, jsonPointer("/minLong").extract(Long.class).read(response));
        assertEquals(Long.MAX_VALUE, jsonPointer("/maxLong").extract(Long.class).read(response));
    }

    @Test
    void extractsJsonNullAndCopiesMutableNodes() {
        assertTrue(jsonPointer("/null").extract(JsonNode.class).read(response).isNull());
        var extraction = jsonPointer("/object").extract(JsonNode.class);
        ((ObjectNode) extraction.read(response)).put("id", 99);
        assertEquals(1, extraction.read(response).get("id").intValue());
    }

    @Test
    void reportsDistinctExtractionFailuresWithPathAndType() {
        assertFailure("/missing", String.class, MISSING, 0);
        assertFailure("/null", String.class, NULL_VALUE, -1);
        assertFailure("/fraction", Integer.class, TYPE_MISMATCH, -1);
        assertFailure("/numericText", Long.class, TYPE_MISMATCH, -1);
        assertFailure("/confirmed", String.class, TYPE_MISMATCH, -1);
        assertFailure("/largeInt", Integer.class, OUT_OF_RANGE, -1);
        assertFailure("/largeLong", Long.class, OUT_OF_RANGE, -1);
        assertFailure("/lowLong", Long.class, OUT_OF_RANGE, -1);
        assertFailure("/array/01", String.class, PATH_TYPE_MISMATCH, 1);
        assertFailure("/zero/child", String.class, PATH_TYPE_MISMATCH, 1);
        assertThrows(IllegalArgumentException.class, () -> jsonPointer("/zero").extract(Double.class));
    }

    private <T> void assertFailure(String path, Class<T> type, JsonExtraction.DetailReason reason, int segmentIndex) {
        var failure = assertThrows(ResponseException.class, () -> jsonPointer(path).extract(type).read(response));
        assertEquals(CANNOT_EXTRACT_DATA, failure.reason());
        assertEquals(EXTRACT, failure.phase());
        assertEquals(new JsonExtraction.Detail(reason, path, type, segmentIndex), failure.extractionDetail());
    }
}
