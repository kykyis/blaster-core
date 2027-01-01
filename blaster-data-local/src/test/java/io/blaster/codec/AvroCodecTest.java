package io.blaster.codec;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import io.blaster.bootstrap.CodecCatalog;
import io.blaster.spi.Codec;
import io.blaster.spi.CodecException;
import io.blaster.spi.CodecException.Reason;

import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.util.Utf8;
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

    @Test
    void checksLengthsAndCumulativeCountsBeforeMaterializingValues() {
        var schema = schema("""
                {"name":"items","type":{"type":"array","items":"null"}}
                """);
        var codec = codec(new AvroCodecProvider(schema));

        // Two blocks of 524288 nulls occupy no item bytes and exceed the combined budget.
        byte[] block = {(byte) 0x80, (byte) 0x80, 64};
        byte[] excessive = {block[0], block[1], block[2], block[0], block[1], block[2], 0};
        var failure = assertThrows(CodecException.class, () -> codec.decode(excessive));
        assertEquals(Reason.DECODE, failure.reason());

        var text = codec(new AvroCodecProvider(schema("""
                {"name":"text","type":"string"}
                """)));
        assertThrows(CodecException.class, () -> text.decode(block));
    }

    @Test
    void acceptsNestedValuesAndChecksSizedBlocks() {
        var nested = schema("""
                {"name":"items","type":{"type":"map","values":{"type":"array","items":["null","string"]}}}
                """);
        var record = new GenericData.Record(nested);
        record.put("items", Map.of(new Utf8("order"), List.of(new Utf8("item"))));
        var codec = codec(new AvroCodecProvider(nested));

        assertEquals(record, codec.decode(codec.encode(record)));

        var integers = codec(new AvroCodecProvider(schema("""
                {"name":"items","type":{"type":"array","items":"int"}}
                """)));
        assertEquals(List.of(42), integers.decode(new byte[]{1, 2, 84, 0}).get("items"));
        assertThrows(CodecException.class, () -> integers.decode(new byte[]{1, 4, 84, 0}));
    }

    @Test
    void boundsRecursionBeforeConstructingRecords() {
        var recursive = schema("""
                {"name":"next","type":["null","Order"]}
                """);
        var codec = codec(new AvroCodecProvider(recursive));

        // Each record consumes one level plus one union, followed by a final null.
        var chain = new byte[31];
        Arrays.fill(chain, 0, chain.length - 1, (byte) 2);
        var deeper = Arrays.copyOf(chain, 32);
        deeper[30] = 2;

        assertArrayEquals(chain, codec.encode(codec.decode(chain)));
        assertEquals(Reason.DECODE, assertThrows(CodecException.class, () -> codec.decode(deeper)).reason());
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
