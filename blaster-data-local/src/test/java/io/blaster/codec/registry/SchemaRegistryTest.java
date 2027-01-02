package io.blaster.codec.registry;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import io.blaster.codec.registry.RegistryException.Reason;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SchemaRegistryTest {
    private static final Duration BUDGET = Duration.ofSeconds(5);

    @Test
    void readsOnlyByIdAndBoundsChunkedResponsesInclusively() throws Exception {
        try (var server = new RegistryServer();
                var registry = new SchemaRegistry(server.endpoint(), RegistryServer.BODY.length())) {
            assertEquals("Order", registry.writerSchema(258, BUDGET).getName());
            assertEquals(List.of("GET /registry/schemas/ids/258"), server.requests);

            server.reply(200, RegistryServer.BODY + " ");
            assertFailure(registry, Reason.TRANSPORT);
        }
    }

    @Test
    void distinguishesMissingSchemaFromServiceAndParsingFailures() throws Exception {
        try (var server = new RegistryServer(); var registry = new SchemaRegistry(server.endpoint(), 4096)) {
            server.reply(404, "{\"error_code\":40403,\"message\":\"secret\"}");
            assertFailure(registry, Reason.NOT_FOUND);

            server.reply(503, "secret");
            assertFailure(registry, Reason.HTTP_STATUS);

            for (var body : List.of("secret", "{}", "{\"schema\":\"secret\"}",
                    RegistryServer.BODY + " {}", RegistryServer.BODY.replace("Order", "bad name"),
                    RegistryServer.BODY.replace("{\"schema\":", "{\"schemaType\":\"JSON\",\"schema\":"))) {
                server.reply(200, body);
                assertFailure(registry, Reason.INVALID_SCHEMA);
            }
        }
    }

    private static void assertFailure(SchemaRegistry registry, Reason reason) {
        var failure = assertThrows(RegistryException.class, () -> registry.writerSchema(1, BUDGET));

        assertEquals(reason, failure.reason());
        assertNull(failure.getCause());
        assertFalse(failure.toString().contains("secret"));
    }

    @Test
    void expiredBudgetDoesNotStartRequest() throws Exception {
        try (var server = new RegistryServer(); var registry = new SchemaRegistry(server.endpoint(), 4096)) {
            var failure = assertThrows(RegistryException.class, () -> registry.writerSchema(1, Duration.ZERO));

            assertEquals(Reason.TIMEOUT, failure.reason());
            assertTrue(server.requests.isEmpty());
        }
    }

    @Test
    void timeoutCoversStalledBody() throws Exception {
        stalledBody(false);
    }

    @Test
    void interruptionCancelsStalledBodyAndRestoresFlag() throws Exception {
        stalledBody(true);
    }

    private static void stalledBody(boolean cancel) throws Exception {
        var headers = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        try (var server = new RegistryServer(); var registry = new SchemaRegistry(server.endpoint(), 4096)) {
            server.respond(exchange -> {
                exchange.sendResponseHeaders(200, 0);
                headers.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });

            var budget = cancel ? Duration.ofSeconds(30) : Duration.ofSeconds(1);
            var lookup = new FutureTask<>(() -> {
                var failure = assertThrows(RegistryException.class, () -> registry.writerSchema(1, budget));
                assertEquals(cancel, Thread.currentThread().isInterrupted());
                return failure.reason();
            });

            var thread = Thread.startVirtualThread(lookup);
            try {
                assertTrue(headers.await(5, TimeUnit.SECONDS));
                if (cancel) {
                    thread.interrupt();
                }

                assertEquals(cancel ? Reason.CANCELLED : Reason.TIMEOUT, lookup.get(5, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
        }
    }
}
