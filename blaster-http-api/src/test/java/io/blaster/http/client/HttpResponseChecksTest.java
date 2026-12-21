package io.blaster.http.client;

import io.blaster.api.failure.Failure;
import io.blaster.http.failure.HttpFailure;
import io.blaster.http.response.JsonChecks;

import org.junit.jupiter.api.Test;

import static io.blaster.http.HttpFixtures.*;
import static io.blaster.http.response.JsonPointer.jsonPointer;
import static org.junit.jupiter.api.Assertions.*;

class HttpResponseChecksTest {
    @Test
    void checksStatusBeforeJsonAndSkipsLaterChecksAfterFailure() throws Exception {
        var request = withResponse(raw("{")).get("http://localhost").send()
                .checkStatus("created", 200)
                .check("id", value -> fail("JSON check must be skipped"));
        var result = request.asJson().evaluate(USER);
        assertEquals("CHECK_FAILED", result.failure().reason());
        assertEquals(Failure.Phase.CHECK, result.failure().phase());
        assertEquals("created", result.failure().check().name());
        assertEquals(new HttpClient.StatusMismatch(200, 201), result.failure().check().detail());
    }

    @Test
    void preservesJsonErrorsAndMaterializesBodyAfterMetadataChecks() throws Exception {
        var request = withResponse(raw("{")).get("http://localhost").send();
        var jsonFirst = request.check("id", JsonChecks.exists(jsonPointer("/id"))).checkStatus("status", 200);
        var failure = jsonFirst.asJson().evaluate(USER).failure();

        assertEquals("INVALID_JSON", failure.reason());
        assertEquals(Failure.Phase.DECODE_JSON, failure.phase());
        assertEquals("id", failure.check().name());
        assertNotNull(new HttpFailure(failure).rawResponse());
        assertEquals("INVALID_JSON", request.checkStatus("created", 201).asJson().evaluate(USER).failure().reason());
    }

    @Test
    void rejectsDuplicateStatusCheckNames() {
        var request = withResponse(raw("{")).get("http://localhost").send();

        assertThrows(IllegalArgumentException.class,
                () -> request.checkStatus("created", 201).checkStatus("created", 201));
    }
}
