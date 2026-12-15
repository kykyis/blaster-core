package io.blaster.http.response;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

import static io.blaster.http.HttpFixtures.raw;
import static io.blaster.http.response.JsonChecks.*;
import static io.blaster.http.response.JsonChecks.DetailReason.*;
import static io.blaster.http.response.JsonPointer.jsonPointer;
import static org.junit.jupiter.api.Assertions.*;

class JsonChecksTest {
    @Test
    void distinguishesMissingNullAndPathMismatchForAllChecks() throws Exception {
        var response = raw("{\"null\":null,\"array\":[1]}");
        var jsonNull = raw("null").asJson().body();
        var present = jsonPointer("/null");
        assertTrue(exists(present).evaluate(response).passed());
        assertFalse(notExists(present).evaluate(response).passed());
        assertTrue(equalTo(present, jsonNull).evaluate(response).passed());

        var missing = jsonPointer("/missing");
        assertTrue(notExists(missing).evaluate(response).passed());
        for (var check : java.util.List.of(exists(missing), equalTo(missing, jsonNull),
                notEqualTo(missing, jsonNull))) {
            var result = check.evaluate(response);
            assertFalse(result.passed());
            assertEquals(new Detail(MISSING, "/missing", 0), result.detail());
        }

        var mismatch = jsonPointer("/array/01");
        for (var check : java.util.List.of(exists(mismatch), notExists(mismatch),
                equalTo(mismatch, jsonNull), notEqualTo(mismatch, jsonNull))) {
            var result = check.evaluate(response);
            assertFalse(result.passed());
            assertEquals(new Detail(PATH_TYPE_MISMATCH, "/array/01", 1), result.detail());
        }
    }

    @Test
    void comparesNumbersExactlyAndHonorsArrayOrderAndObjectKeys() throws Exception {
        var response = raw("""
                {"b":[{"n":1},2],"a":1.000000000000000000001}
                """);
        var expected = raw("""
                {"a":1.0000000000000000000010,"b":[{"n":1.0},2e0]}
                """).asJson().body();
        assertTrue(equalTo(jsonPointer(""), expected).evaluate(response).passed());
        assertFalse(notEqualTo(jsonPointer(""), expected).evaluate(response).passed());
        assertTrue(notEqualTo(jsonPointer("/a"), raw("1").asJson().body()).evaluate(response).passed());
        assertTrue(notEqualTo(jsonPointer("/b/0/n"), raw("\"1\"").asJson().body()).evaluate(response).passed());
        assertTrue(notEqualTo(jsonPointer("/b"), raw("[2,{\"n\":1}]").asJson().body()).evaluate(response).passed());
    }

    @Test
    void comparesNestedNullWithoutTreatingMissingFieldsAsNull() throws Exception {
        var response = raw("{\"items\":[{\"value\":null}]}");
        var same = raw("{\"items\":[{\"value\":null}]}").asJson().body();
        var missing = raw("{\"items\":[{\"other\":null}]}").asJson().body();

        assertTrue(equalTo(jsonPointer(""), same).evaluate(response).passed());
        assertFalse(equalTo(jsonPointer(""), missing).evaluate(response).passed());
    }

    @Test
    void snapshotsExpectedTreesAndPreservesJsonDecodingFailures() throws Exception {
        var expected = (ObjectNode) raw("{\"id\":1}").asJson().body();
        var check = equalTo(jsonPointer(""), expected);
        expected.put("id", 99);
        assertTrue(check.evaluate(raw("{\"id\":1}")).passed());
        assertEquals(ResponseException.Reason.INVALID_JSON,
                assertThrows(ResponseException.class, () -> check.evaluate(raw("{"))).reason());
    }
}
