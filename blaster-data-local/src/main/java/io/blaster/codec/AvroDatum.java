package io.blaster.codec;

import java.util.Collection;
import java.util.Map;

import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.IndexedRecord;

/** Match record layouts before the Avro writer reads fields by position. */
final class AvroDatum {
    private final AvroLimits limits = new AvroLimits();

    private AvroDatum() {
    }

    static void validate(Schema schema, Object value) {
        new AvroDatum().visit(schema, value, 1);
    }

    private void visit(Schema schema, Object value, int depth) {
        limits.visit(depth);
        switch (schema.getType()) {
            case RECORD -> {
                if (!(value instanceof IndexedRecord record) || !schema.equals(record.getSchema())) {
                    throw new IllegalArgumentException("Unexpected Avro record layout");
                }

                for (var field : schema.getFields()) {
                    visit(field.schema(), record.get(field.pos()), depth + 1);
                }
            }
            case ARRAY -> {
                for (var item : (Collection<?>) value) {
                    visit(schema.getElementType(), item, depth + 1);
                }
            }
            case MAP -> {
                for (var entry : ((Map<?, ?>) value).entrySet()) {
                    if (!(entry.getKey() instanceof CharSequence)) {
                        throw new IllegalArgumentException("Expected an Avro string key");
                    }

                    visit(schema.getValueType(), entry.getValue(), depth + 1);
                }
            }
            case UNION -> visit(branch(schema, value), value, depth + 1);
            default -> {
                if (!GenericData.get().validate(schema, value)) {
                    throw new IllegalArgumentException("Datum does not match the writer schema");
                }
            }
        }
    }

    private static Schema branch(Schema union, Object value) {
        // An unresolved Avro union formats the datum in its exception. Avoid
        // stringifying a potentially cyclic container before checking depth.
        Integer index = switch (value) {
            case IndexedRecord record -> union.getIndexNamed(record.getSchema().getFullName());
            case Collection<?> items -> union.getIndexNamed("array");
            case Map<?, ?> entries -> union.getIndexNamed("map");
            case null, default -> GenericData.get().resolveUnion(union, value);
        };

        if (index == null) {
            throw new IllegalArgumentException("Unexpected Avro union branch");
        }

        return union.getTypes().get(index);
    }
}
