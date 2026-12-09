package io.blaster.http.client;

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
}
