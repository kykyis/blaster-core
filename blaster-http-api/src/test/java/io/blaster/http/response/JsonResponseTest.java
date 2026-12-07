package io.blaster.http.response;

import java.util.concurrent.atomic.AtomicInteger;


import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

import static io.blaster.http.HttpFixtures.raw;
import static io.blaster.http.response.ResponseException.Phase.DECODE_JSON;
import static io.blaster.http.response.ResponseException.Reason.INVALID_JSON;
import static org.junit.jupiter.api.Assertions.*;

class JsonResponseTest {
    @Test
    void cachesTheInternalTreeAndReturnsCallerOwnedCopies() {
        var raw = raw("{\"nested\":{\"id\":1}}");
        assertEquals(201, raw.status());
        var first = raw.asJson();
        assertSame(raw.headers(), first.headers());
        assertEquals(201, first.status());
        ((ObjectNode) first.body().get("nested")).put("id", 99);
        assertEquals(1, raw.asJson().body().get("nested").get("id").intValue());
        assertSame(raw.jsonTree(), raw.jsonTree());
        assertNotSame(raw.jsonTree(), first.body());
        assertNotSame(raw.jsonTree(), raw("{\"nested\":{\"id\":1}}").jsonTree());
    }

    @Test
    void invokesTheParserOnlyOnceForEitherOutcome() {
        var calls = new AtomicInteger();
        var success = new JsonBody();
        var parsed = success.get(() -> {
            calls.incrementAndGet();
            return raw("null").jsonTree();
        });
        assertSame(parsed, success.get(() -> fail("JSON was parsed again")));

        var failure = new JsonBody();
        var cause = new IllegalArgumentException("Invalid input");
        var first = assertThrows(ResponseException.class, () -> failure.get(() -> {
            calls.incrementAndGet();
            throw new ResponseException(INVALID_JSON, DECODE_JSON, "Invalid JSON", cause);
        }));
        var second = assertThrows(ResponseException.class, () -> failure.get(() -> fail("JSON was parsed again")));
        assertEquals(2, calls.get());
        assertEquals(first.reason(), second.reason());
        assertEquals(first.phase(), second.phase());
        assertSame(cause, second.getCause());
    }
}
