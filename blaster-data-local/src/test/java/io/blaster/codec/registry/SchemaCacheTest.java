package io.blaster.codec.registry;

import java.time.Duration;
import java.util.List;

import io.blaster.codec.registry.RegistryException.Reason;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SchemaCacheTest {
    private static final Duration BUDGET = Duration.ofSeconds(5);

    @Test
    void hitsRefreshRecencyAndDoNotExposeCachedSchema() throws Exception {
        try (var server = new RegistryServer(); var registry = new SchemaRegistry(server.endpoint(), 4096, 2)) {
            registry.writerSchema(1, BUDGET).addAlias("Untrusted");
            registry.writerSchema(2, BUDGET);
            assertTrue(registry.writerSchema(1, BUDGET).getAliases().isEmpty());

            registry.writerSchema(3, BUDGET);
            registry.writerSchema(2, BUDGET);

            assertEquals(List.of("GET /registry/schemas/ids/1", "GET /registry/schemas/ids/2",
                    "GET /registry/schemas/ids/3", "GET /registry/schemas/ids/2"), server.requests);
        }
    }

    @Test
    void isolatesRegistriesAndRetriesFailuresWithoutEvictingSuccessfulEntries() throws Exception {
        try (var server = new RegistryServer();
                var other = new RegistryServer();
                var first = new SchemaRegistry(server.endpoint(), 4096, 1);
                var second = new SchemaRegistry(other.endpoint(), 4096, 1)) {
            other.reply(200, RegistryServer.BODY.replace("Order", "Invoice"));
            assertEquals("Order", first.writerSchema(1, BUDGET).getName());
            assertEquals("Invoice", second.writerSchema(1, BUDGET).getName());

            server.reply(404, "{\"error_code\":40403}");
            assertThrows(RegistryException.class, () -> first.writerSchema(2, BUDGET));
            server.reply(200, "{}");
            assertThrows(RegistryException.class, () -> first.writerSchema(2, BUDGET));
            assertEquals("Order", first.writerSchema(1, BUDGET).getName());

            server.reply(200, RegistryServer.BODY);
            assertEquals("Order", first.writerSchema(2, BUDGET).getName());
            assertEquals(4, server.requests.size());
            assertEquals(1, other.requests.size());
        }
    }

    @Test
    void hitsHonorExpiredBudgets() throws Exception {
        try (var server = new RegistryServer(); var registry = new SchemaRegistry(server.endpoint(), 4096)) {
            registry.writerSchema(1, BUDGET);

            var failure = assertThrows(RegistryException.class, () -> registry.writerSchema(1, Duration.ZERO));

            assertEquals(Reason.TIMEOUT, failure.reason());
            assertEquals(1, server.requests.size());
        }
    }
}
