package io.blaster.codec;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.blaster.bootstrap.CodecCatalog;
import io.blaster.spi.Codec;
import io.blaster.spi.CodecException;
import io.blaster.spi.CodecException.Reason;

import org.apache.avro.Schema;
import org.apache.avro.SchemaBuilder;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.util.Utf8;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AvroEncodingTest {
    private static final Schema RECURSIVE = new Schema.Parser().parse("""
                {"type":"record","name":"Root","fields":[{"name":"next","type":["null","Root"]}]}
                """);
    private static final Schema PAIR = SchemaBuilder.record("Pair").fields().requiredInt("a").requiredInt("b")
            .endRecord();
    private static final Schema REVERSED = SchemaBuilder.record("Pair").fields().requiredInt("b").requiredInt("a")
            .endRecord();

    private static final Schema ROOT = SchemaBuilder.record("Root").fields()
            .name("direct").type(PAIR).noDefault()
            .name("array").type().array().items(PAIR).noDefault()
            .name("map").type().map().values(PAIR).noDefault()
            .name("union").type(Schema.createUnion(Schema.create(Schema.Type.NULL), PAIR)).noDefault()
            .endRecord();

    @Test
    void preservesValuesAtEveryRecordPosition() {
        var codec = codec(ROOT, 128);
        var record = nestedRecord();

        var decoded = codec.decode(codec.encode(record));
        assertEquals(record, decoded);
        var nested = (GenericRecord) decoded.get("direct");
        assertEquals(1, nested.get("a"));
        assertEquals(2, nested.get("b"));
    }

    @Test
    void rejectsReorderedFieldsAtEveryRecordPosition() {
        var codec = codec(ROOT, 128);
        var record = nestedRecord();
        var invalid = pair(REVERSED);

        for (var field : ROOT.getFields()) {
            var changed = new GenericData.Record(record, false);
            Object wrong = switch (field.name()) {
                case "array" -> List.of(invalid);
                case "map" -> Map.of(new Utf8("key"), invalid);
                default -> invalid;
            };

            changed.put(field.pos(), wrong);
            assertEncodeFailure(codec, changed);
        }
    }

    @Test
    void boundsDeepAndCyclicRecordsBeforeWritingAnyBytes() {
        var codec = codec(RECURSIVE, 1);
        var cycle = new GenericData.Record(RECURSIVE);
        cycle.put("next", cycle);

        assertEncodeFailure(codec, chain(RECURSIVE, 4096));
        assertEncodeFailure(codec, cycle);

        var wrongBranch = new GenericData.Record(RECURSIVE);
        var recursiveList = new ArrayList<Object>();
        recursiveList.add(List.of(recursiveList));
        wrongBranch.put("next", recursiveList);
        assertEncodeFailure(codec, wrongBranch);
    }

    @Test
    void countsRecordsAndUnionBranchesAtTheSameDepthAsDecode() {
        var codec = codec(RECURSIVE, 128);
        var accepted = chain(RECURSIVE, 31);

        assertEquals(accepted, codec.decode(codec.encode(accepted)));
        assertEncodeFailure(codec, chain(RECURSIVE, 32));
    }

    private static GenericRecord chain(Schema schema, int length) {
        GenericRecord tail = null;
        for (int index = 0; index < length; index++) {
            var record = new GenericData.Record(schema);
            record.put("next", tail);
            tail = record;
        }

        return tail;
    }

    private static GenericData.Record nestedRecord() {
        var record = new GenericData.Record(ROOT);
        var valid = pair(PAIR);

        record.put("direct", valid);
        record.put("array", List.of(valid));
        record.put("map", Map.of(new Utf8("key"), valid));
        record.put("union", valid);
        return record;
    }

    private static GenericData.Record pair(Schema schema) {
        var pair = new GenericData.Record(schema);
        pair.put("a", 1);
        pair.put("b", 2);
        return pair;
    }

    private static Codec<GenericRecord> codec(Schema writer, int outputLimit) {
        return CodecCatalog.of(new AvroCodecProvider(writer)).require("avro", GenericRecord.class, 128, outputLimit);
    }

    private static void assertEncodeFailure(Codec<GenericRecord> codec, GenericRecord record) {
        var failure = assertThrows(CodecException.class, () -> codec.encode(record));
        assertEquals(Reason.ENCODE, failure.reason());
        assertEquals("Codec avro: ENCODE", failure.getMessage());
        assertNull(failure.getCause());
        assertEquals(0, failure.getSuppressed().length);
    }
}
