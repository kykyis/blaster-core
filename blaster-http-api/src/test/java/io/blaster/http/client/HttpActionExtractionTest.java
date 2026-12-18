package io.blaster.http.client;

import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.failure.Failure;
import io.blaster.http.response.JsonChecks;

import org.junit.jupiter.api.Test;

import static io.blaster.http.HttpFixtures.*;
import static io.blaster.http.response.JsonPointer.jsonPointer;
import static org.junit.jupiter.api.Assertions.*;

class HttpActionExtractionTest {
    @Test
    void returnsTheSelectedValueAndDistinguishesMissingFromPresentNull() throws Exception {
        var request = withResponse(raw("{\"id\":\"order-7\"}")).get("http://localhost").send()
                .check("id exists", JsonChecks.exists(jsonPointer("/id")));
        assertEquals("order-7", request.extract().jsonPointer("/id", String.class).action().evaluate(USER).value());

        var missing = request.extract().jsonPointer("/other", String.class);
        assertEquals(Failure.Phase.EXTRACT, missing.action().evaluate(USER).failure().phase());
        var recovered = missing.orElse(null).action().evaluate(USER);
        assertTrue(recovered.hasValue());
        assertNull(recovered.value());
    }

    @Test
    void skipsExtractionAfterTheFirstCheckFailure() throws Exception {
        var request = withResponse(raw("{")).get("http://localhost").send().checkStatus("ok", 200);
        var result = request.extract().jsonPointer("/id", String.class).action().evaluate(USER);
        assertEquals("CHECK_FAILED", result.failure().reason());
    }

    @Test
    void reportsInvalidAndThrowingChecksWithoutExtracting() throws Exception {
        var attempts = new AtomicInteger();
        var later = new AtomicInteger();
        var request = withResponse(raw("{")).get("http://localhost").send();

        var invalid = request.check("invalid", response -> {
            attempts.incrementAndGet();
            return null;
        }).check("later", response -> {
            later.incrementAndGet();
            return null;
        }).asJson().evaluate(USER).failure();

        assertEquals("INVALID_CHECK_RESULT", invalid.reason());
        assertEquals(Failure.Phase.CHECK, invalid.phase());
        assertEquals("invalid", invalid.check().name());
        assertEquals(1, attempts.get());
        assertEquals(0, later.get());

        var cause = new IllegalArgumentException("check failed");
        var failed = request.check("throwing", response -> {
            attempts.incrementAndGet();
            throw cause;
        }).asJson().evaluate(USER).failure();

        assertEquals("IllegalArgumentException", failed.reason());
        assertEquals(Failure.Phase.CHECK, failed.phase());
        assertEquals("throwing", failed.check().name());
        assertSame(cause, failed.cause());
        assertEquals(2, attempts.get());
    }
}
