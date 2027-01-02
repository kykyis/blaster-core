package io.blaster.codec.registry;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import io.blaster.codec.registry.RegistryException.Reason;
import io.blaster.spi.CodecException;

import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ConfluentAvroTest {
    private static final Duration BUDGET = Duration.ofSeconds(5);
    // v0, ID 0x00000102 in network order, Avro zigzag encoding of int 42.
    private static final byte[] REFERENCE = {0, 0, 0, 1, 2, 84};
    private static final String VERSION = """
            {"subject":"orders","version":7,"id":258,
            """ + RegistryServer.BODY.substring(1);
    private static final Schema READER = new Schema.Parser().parse("""
            {"type":"record","name":"Order","fields":[{"name":"id","type":"long"},
                {"name":"currency","type":"string","default":"USD"}]}
            """);

    @Test
    void isolatesScalarSchemasAndRetainsReaderDefaultsAndFieldMetadata() throws Exception {
        var schema = new Schema.Parser().parse("""
                {"type":"record","name":"Order","doc":"Purchase","fields":[
                    {"name":"id","type":"long","aliases":["legacy"],"doc":"Identifier","order":"descending"},
                    {"name":"currency","type":"string","default":"USD"}]}
                """);

        try (var server = new RegistryServer(); var registry = new SchemaRegistry(server.endpoint(), 4096)) {
            var reader = new ConfluentAvroReader(registry, schema, 6);
            var first = reader.decode(REFERENCE, BUDGET);
            first.getSchema().addAlias("Modified");
            first.getSchema().getField("id").addAlias("Modified");
            first.getSchema().getField("id").schema().addProp("changed", true);

            var next = reader.decode(REFERENCE, BUDGET);

            assertEquals(schema.toString(), next.getSchema().toString());
            assertEquals(42L, next.get("id"));
            assertEquals("USD", next.get("currency").toString());
            assertEquals(1, server.requests.size());
        }
    }

    @Test
    void isolatesReturnedSchemasIncludingNestedRecordsAcrossCacheHits() throws Exception {
        var schema = new Schema.Parser().parse("""
                {"type":"record","name":"Order","fields":[{"name":"id","type":"int"},
                    {"name":"details","type":{"type":"record","name":"Details","fields":[]},"default":{}}]}
                """);

        try (var server = new RegistryServer(); var registry = new SchemaRegistry(server.endpoint(), 4096)) {
            var reader = new ConfluentAvroReader(registry, schema, 6);
            var first = reader.decode(REFERENCE, BUDGET);
            first.getSchema().addAlias("Modified");
            first.getSchema().getField("id").addAlias("ChangedField");
            ((GenericRecord) first.get("details")).getSchema().addAlias("ChangedDetails");

            var next = reader.decode(REFERENCE, BUDGET);
            var details = (GenericRecord) next.get("details");

            assertTrue(next.getSchema().getAliases().isEmpty());
            assertTrue(next.getSchema().getField("id").aliases().isEmpty());
            assertTrue(details.getSchema().getAliases().isEmpty());
            assertSame(next.getSchema().getField("details").schema(), details.getSchema());
            assertEquals(1, server.requests.size());
        }
    }

    @Test
    void writesPinnedHeaderAndRecordEvenAfterRegistryChanges() throws Exception {
        try (var server = new RegistryServer(); var registry = new SchemaRegistry(server.endpoint(), 4096)) {
            server.reply(200, VERSION);
            var writer = registry.prepare("orders", 7, BUDGET);
            var record = new GenericData.Record(writer.schema());
            record.put("id", 42);

            server.reply(200, VERSION.replace("258", "259").replace("Order", "Invoice"));
            assertArrayEquals(REFERENCE, writer.encode(record, 6));

            for (int limit : new int[]{4, 5}) {
                var failure = assertThrows(CodecException.class, () -> writer.encode(record, limit));
                assertEquals(CodecException.Reason.OUTPUT_LIMIT, failure.reason());
            }

            assertEquals(List.of("GET /registry/subjects/orders/versions/7"), server.requests);
        }
    }

    @Test
    void readsIndependentBytesWithDefaultsAndLooksUpEachNewWriterId() throws Exception {
        try (var server = new RegistryServer(); var registry = new SchemaRegistry(server.endpoint(), 4096, 1)) {
            var reader = new ConfluentAvroReader(registry, READER, 6);

            assertEquals(42L, reader.decode(REFERENCE, BUDGET).get("id"));
            assertEquals("USD", reader.decode(REFERENCE, BUDGET).get("currency").toString());
            assertEquals(List.of("GET /registry/schemas/ids/258"), server.requests);

            byte[] another = {0, 0, 0, 0, 7, 84};
            server.reply(200, RegistryServer.BODY.replace("int", "boolean"));
            assertRejected(reader, another, Reason.INCOMPATIBLE_SCHEMA);

            server.reply(404, "{\"error_code\":40403,\"message\":\"secret\"}");
            assertRejected(reader, REFERENCE, Reason.UNKNOWN_ID);
            assertEquals(3, server.requests.size());
        }
    }

    @Test
    void proxyAndUnrelatedRegistryErrorsDoNotIdentifyUnknownMessages() throws Exception {
        try (var server = new RegistryServer(); var registry = new SchemaRegistry(server.endpoint(), 4096)) {
            var reader = new ConfluentAvroReader(registry, READER, 6);

            for (var body : List.of("<html>secret proxy route</html>", "", "{}", "{\"error_code\":40401}",
                    "{\"error_code\":\"40403\"}", "{\"error_code\":40403.0}", "{\"error_code\":40403} {}")) {
                server.reply(404, body);
                assertRejected(reader, REFERENCE, Reason.HTTP_STATUS);
            }

            server.reply(200, RegistryServer.BODY);
            assertEquals(42L, reader.decode(REFERENCE, BUDGET).get("id"));
        }
    }

    @Test
    void rejectsInvalidFramesAndOversizeInputBeforeLookup() throws Exception {
        try (var server = new RegistryServer(); var registry = new SchemaRegistry(server.endpoint(), 4096)) {
            var reader = new ConfluentAvroReader(registry, READER, 6);

            for (int length = 0; length < 5; length++) {
                assertRejected(reader, Arrays.copyOf(REFERENCE, length), Reason.SHORT_HEADER);
            }
            assertRejected(reader, new byte[]{1, 0, 0, 1, 2}, Reason.UNKNOWN_MAGIC);
            assertRejected(reader, new byte[5], Reason.UNKNOWN_ID);

            var limit = assertThrows(CodecException.class, () -> reader.decode(new byte[7], BUDGET));
            var missing = assertThrows(CodecException.class, () -> reader.decode(null, BUDGET));

            assertEquals(CodecException.Reason.INPUT_LIMIT, limit.reason());
            assertEquals(CodecException.Reason.TYPE, missing.reason());
            assertTrue(server.requests.isEmpty());
        }
    }

    @Test
    void preservesLocalRejectionOfTruncationAndTrailingBytes() throws Exception {
        try (var server = new RegistryServer(); var registry = new SchemaRegistry(server.endpoint(), 4096)) {
            var reader = new ConfluentAvroReader(registry, READER, 7);

            for (int length : new int[]{5, 7}) {
                var bytes = Arrays.copyOf(REFERENCE, length);
                var failure = assertThrows(CodecException.class, () -> reader.decode(bytes, BUDGET));

                assertEquals(CodecException.Reason.DECODE, failure.reason());
                assertNull(failure.getCause());
            }
        }
    }

    private static void assertRejected(ConfluentAvroReader reader, byte[] bytes, Reason expected) {
        var failure = assertThrows(RegistryException.class, () -> reader.decode(bytes, BUDGET));

        assertEquals(expected, failure.reason());
        assertNull(failure.getCause());
        assertFalse(failure.toString().contains("secret"));
    }
}
