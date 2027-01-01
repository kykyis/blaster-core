package io.blaster.codec;

import java.util.Collection;
import java.util.Map;

import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.IndexedRecord;

/** Match record layouts before the Avro writer reads fields by position. */
final class AvroDatum {
    private AvroDatum() {
    }

    static void validate(Schema schema, Object value) {
        switch (schema.getType()) {
            case RECORD -> {
                if (!(value instanceof IndexedRecord record) || !schema.equals(record.getSchema())) {
                    throw new IllegalArgumentException("Unexpected Avro record layout");
                }

                for (var field : schema.getFields()) {
                    validate(field.schema(), record.get(field.pos()));
                }
            }
            case ARRAY -> {
                for (var item : (Collection<?>) value) {
                    validate(schema.getElementType(), item);
                }
            }
            case MAP -> {
                for (var item : ((Map<?, ?>) value).values()) {
                    validate(schema.getValueType(), item);
                }
            }
            case UNION -> {
                int branch = GenericData.get().resolveUnion(schema, value);
                validate(schema.getTypes().get(branch), value);
            }
            default -> {
                if (!GenericData.get().validate(schema, value)) {
                    throw new IllegalArgumentException("Datum does not match the writer schema");
                }
            }
        }
    }
}
