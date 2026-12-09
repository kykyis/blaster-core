package io.blaster.http.response;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

import static io.blaster.http.HttpFixtures.raw;
import static io.blaster.http.response.JsonLookup.Status.*;
import static io.blaster.http.response.JsonPointer.jsonPointer;
import static org.junit.jupiter.api.Assertions.*;

class JsonLookupTest {
    private final RawResponse response = raw("""
            {"":"empty","item.id":"literal","01":"numeric key","items":[null,{"id":7}],
             "a/b":{"~id":true},"scalar":42}
            """);

    @Test
    void findsTheRootLiteralKeysAndExplicitNull() {
        assertTrue(jsonPointer("").lookup(response).node().orElseThrow().isObject());
        assertEquals("empty", jsonPointer("/").lookup(response).node().orElseThrow().stringValue());
        assertEquals("literal", jsonPointer("/item.id").lookup(response).node().orElseThrow().stringValue());
        assertEquals("numeric key", jsonPointer("/01").lookup(response).node().orElseThrow().stringValue());
        assertTrue(jsonPointer("/a~1b/~0id").lookup(response).node().orElseThrow().booleanValue());
        assertTrue(jsonPointer("/items/0").lookup(response).node().orElseThrow().isNull());
        assertEquals(7, jsonPointer("/items/1/id").lookup(response).node().orElseThrow().intValue());
    }

    @Test
    void distinguishesAFirstMissingSegmentFromAnInvalidTraversal() {
        for (String path : new String[]{"/absent/next", "/items/2", "/items/2147483648",
                "/items/999999999999999999999"}) {
            var outcome = jsonPointer(path).lookup(response);
            assertEquals(MISSING, outcome.status(), path);
            assertTrue(outcome.node().isEmpty(), path);
        }
        for (String path : new String[]{"/items/01", "/items/-", "/items/-1", "/items/", "/items/１",
                "/items/999999999999999999999x", "/items/0/id", "/scalar/child"}) {
            assertEquals(PATH_TYPE_MISMATCH, jsonPointer(path).lookup(response).status(), path);
        }
        assertEquals(2, jsonPointer("/items/0/id").lookup(response).segmentIndex());
    }

    @Test
    void returnsCopiesOfMutableSubtrees() {
        var pointer = jsonPointer("/items/1");
        var first = pointer.lookup(response);
        assertEquals(FOUND, first.status());
        ((ObjectNode) first.node().orElseThrow()).put("id", 99);
        assertEquals(7, pointer.lookup(response).node().orElseThrow().get("id").intValue());
    }
}
