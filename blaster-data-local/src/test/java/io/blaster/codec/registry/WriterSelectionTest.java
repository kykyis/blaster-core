package io.blaster.codec.registry;

import java.time.Duration;
import java.util.List;

import io.blaster.codec.registry.RegistryException.Reason;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WriterSelectionTest {
    private static final Duration BUDGET = Duration.ofSeconds(5);
    private static final String SUBJECT = "orders/a +#?";
    private static final String RESPONSE = """
            {"subject":"orders/a +#?","version":3,"id":258,
            """ + RegistryServer.BODY.substring(1);

    @Test
    void pinsConcreteVersionAndEscapesOnePathSegment() throws Exception {
        try (var server = new RegistryServer(); var registry = new SchemaRegistry(server.endpoint(), 4096)) {
            server.reply(200, RESPONSE);
            var selected = registry.prepare(SUBJECT, 3, BUDGET);

            server.reply(200, RESPONSE.replace("258", "259").replace("Order", "Invoice"));
            selected.schema().addAlias("Modified");

            assertEquals(258, selected.id());
            assertEquals("Order", selected.schema().getName());
            assertTrue(selected.schema().getAliases().isEmpty());
            assertEquals(List.of("GET /registry/subjects/orders%2Fa%20%2B%23%3F/versions/3"), server.requests);
        }
    }

    @Test
    void rejectsLatestMissingAndMismatchedSelectionsDuringPreparation() throws Exception {
        try (var server = new RegistryServer(); var registry = new SchemaRegistry(server.endpoint(), 4096)) {
            assertThrows(RegistryException.class, () -> registry.prepare(SUBJECT, -1, BUDGET));
            assertTrue(server.requests.isEmpty());

            server.reply(404, "<html>secret proxy route</html>");
            assertRejected(registry, Reason.HTTP_STATUS);
            server.reply(404, "{\"error_code\":40403}");
            assertRejected(registry, Reason.HTTP_STATUS);

            for (var body : List.of("{\"error_code\":40401}", "{\"error_code\":40402}")) {
                server.reply(404, body);
                assertRejected(registry, Reason.NOT_FOUND);
            }

            for (var body : List.of(RESPONSE.replace("orders", "other"), RESPONSE.replace(":3,", ":4,"),
                    RESPONSE.replace("258", "0"), RESPONSE.replace("258", "2147483648"),
                    RESPONSE.replace("258", "2.5"), RegistryServer.BODY)) {
                server.reply(200, body);
                assertRejected(registry, Reason.INVALID_SCHEMA);
            }
        }
    }

    private static void assertRejected(SchemaRegistry registry, Reason reason) {
        var failure = assertThrows(RegistryException.class, () -> registry.prepare(SUBJECT, 3, BUDGET));

        assertEquals(reason, failure.reason());
        assertNull(failure.getCause());
    }
}
