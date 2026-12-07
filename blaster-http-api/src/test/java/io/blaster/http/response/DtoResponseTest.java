package io.blaster.http.response;


import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import static io.blaster.http.HttpFixtures.raw;
import static io.blaster.http.response.ResponseException.Phase.*;
import static io.blaster.http.response.ResponseException.Reason.*;
import static org.junit.jupiter.api.Assertions.*;

class DtoResponseTest {
    record Order(int quantity, boolean confirmed, String note) {
    }

    record OrderWithTree(JsonNode details) {
    }

    @Test
    void mapsTheCachedTreeAndPreservesMetadata() {
        var raw = raw("""
                {"quantity":2,"confirmed":true,"note":null,"extra":"ignored"}
                """);
        var tree = raw.jsonTree();
        var result = raw.as(Order.class);
        assertEquals(new Order(2, true, null), result.body());
        assertEquals(201, result.status());
        assertSame(raw.headers(), result.headers());
        assertSame(tree, raw.jsonTree());
    }

    @Test
    void rejectsMissingCreatorValuesAndIncompatibleScalars() {
        for (String body : new String[] {
                "null", "{\"quantity\":2,\"confirmed\":true}",
                "{\"quantity\":null,\"confirmed\":true,\"note\":null}",
                "{\"quantity\":2,\"confirmed\":null,\"note\":null}",
                "{\"quantity\":\"2\",\"confirmed\":true,\"note\":null}",
                "{\"quantity\":2,\"confirmed\":\"true\",\"note\":null}",
                "{\"quantity\":2.0,\"confirmed\":true,\"note\":null}"
        }) {
            var failure = assertThrows(ResponseException.class, () -> raw(body).as(Order.class), body);
            assertEquals(DTO_MAPPING_FAILED, failure.reason(), body);
            assertEquals(MAP_DTO, failure.phase(), body);
        }
    }

    @Test
    void preservesDecodingFailureAndDoesNotExposeTheCachedTree() {
        var failure = assertThrows(ResponseException.class, () -> raw("{").as(Order.class));
        assertEquals(INVALID_JSON, failure.reason());
        assertEquals(DECODE_JSON, failure.phase());

        var raw = raw("{\"details\":{\"id\":1}}");
        var tree = raw.as(ObjectNode.class).body();
        tree.remove("details");
        var dto = raw.as(OrderWithTree.class).body();
        ((ObjectNode) dto.details()).put("id", 99);
        assertEquals(1, raw.asJson().body().get("details").get("id").intValue());
    }
}
