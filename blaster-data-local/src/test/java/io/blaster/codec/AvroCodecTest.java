package io.blaster.codec;

import java.util.Arrays;

import io.blaster.bootstrap.CodecCatalog;
import io.blaster.spi.Codec;
import io.blaster.spi.CodecException;
import io.blaster.spi.CodecException.Reason;

import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AvroCodecTest {
    private static final Schema WRITER = schema("""
            {"name":"id","type":"int"}
            """);
    private static final Schema READER = schema("""
            {"name":"id","type":"long"},
            {"name":"currency","type":"string","default":"USD"}
            """);

    @Test
    void encodesOneUnframedRecordAndUsesLocalReaderDefaults() {
        var original = codec(new AvroCodecProvider(WRITER));
        var evolved = codec(new AvroCodecProvider(WRITER, READER));
        var order = order(42);

        var bytes = original.encode(order);
        var decoded = evolved.decode(bytes);

        assertArrayEquals(new byte[]{84}, bytes);
        assertArrayEquals(bytes, evolved.encode(order));
        assertEquals(order, original.decode(bytes));
        assertEquals(READER, decoded.getSchema());
        assertEquals(42L, decoded.get("id"));
        assertEquals("USD", decoded.get("currency").toString());
    }

    @Test
    void rejectsIncompatibleSchemaPairsAndUnsupportedJavaTypesBeforeUse() {
        var incompatible = schema("""
                {"name":"id","type":"boolean"}
                """);
        var missingDefault = schema("""
                {"name":"id","type":"int"},{"name":"secret","type":"long"}
                """);

        for (var reader : new Schema[]{incompatible, missingDefault}) {
            var failure = assertThrows(CodecException.class, () -> new AvroCodecProvider(WRITER, reader));
            assertEquals(Reason.CONFIGURATION, failure.reason());
            assertNull(failure.getCause());
        }

        var catalog = CodecCatalog.of(new AvroCodecProvider(WRITER));
        assertThrows(CodecException.class, () -> catalog.require("avro", String.class, 16, 16));
    }

    @Test
    void rejectsWrongDatumTruncatedInputAndTrailingRecords() {
        var codec = codec(new AvroCodecProvider(WRITER));
        var bytes = codec.encode(order(1234));

        var invalid = assertThrows(CodecException.class, () -> codec.encode(order("secret")));
        assertEquals(Reason.ENCODE, invalid.reason());
        assertNull(invalid.getCause());
        assertEquals(Reason.ENCODE,
                assertThrows(CodecException.class, () -> codec.encode(new GenericData.Record(READER))).reason());

        for (var size : new int[]{bytes.length - 1, bytes.length + 1}) {
            var damaged = Arrays.copyOf(bytes, size);
            var failure = assertThrows(CodecException.class, () -> codec.decode(damaged));
            assertEquals(Reason.DECODE, failure.reason());
            assertEquals("Codec avro: DECODE", failure.getMessage());
            assertNull(failure.getCause());
        }
    }

    @Test
    void preservesBothByteLimits() {
        var catalog = CodecCatalog.of(new AvroCodecProvider(WRITER));
        var codec = catalog.require("avro", GenericRecord.class, 1, 1);

        assertEquals(Reason.OUTPUT_LIMIT, assertThrows(CodecException.class, () -> codec.encode(order(1234))).reason());
        assertEquals(Reason.INPUT_LIMIT, assertThrows(CodecException.class, () -> codec.decode(new byte[2])).reason());
    }

    private static Schema schema(String fields) {
        return new Schema.Parser().parse("""
                {"type":"record","name":"Order","fields":[%s]}
                """.formatted(fields));
    }

    private static GenericRecord order(Object id) {
        var record = new GenericData.Record(WRITER);
        record.put("id", id);
        return record;
    }

    private static Codec<GenericRecord> codec(AvroCodecProvider provider) {
        return CodecCatalog.of(provider).require("avro", GenericRecord.class, 128, 128);
    }
}
