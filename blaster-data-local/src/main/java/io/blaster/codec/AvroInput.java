package io.blaster.codec;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import org.apache.avro.Schema;
import org.apache.avro.io.BinaryDecoder;
import org.apache.avro.io.DecoderFactory;

/**
 * Check the writer layout without materializing values. Avro may allocate from
 * a declared length before checking whether the bytes are actually present.
 */
final class AvroInput {
    private static final int MAX_DEPTH = 64;
    private static final int MAX_VALUES = 1_000_000;

    private final ByteArrayInputStream input;
    private final BinaryDecoder decoder;
    private int remainingValues = MAX_VALUES;

    private AvroInput(byte[] bytes) {
        input = new ByteArrayInputStream(bytes);
        decoder = DecoderFactory.get().directBinaryDecoder(input, null);
    }

    static void validate(Schema writer, byte[] bytes) throws IOException {
        var probe = new AvroInput(bytes);
        probe.value(writer, 1);

        if (probe.input.available() != 0) {
            throw new IOException("Trailing Avro data");
        }
    }

    private void value(Schema schema, int depth) throws IOException {
        if (depth > MAX_DEPTH || remainingValues == 0) {
            throw new IOException("Avro structure limit exceeded");
        }

        remainingValues--;
        switch (schema.getType()) {
            case RECORD -> {
                for (var field : schema.getFields()) {
                    value(field.schema(), depth + 1);
                }
            }
            case ARRAY -> collection(schema.getElementType(), false, depth);
            case MAP -> collection(schema.getValueType(), true, depth);
            case UNION -> value(schema.getTypes().get(decoder.readIndex()), depth + 1);
            case STRING, BYTES -> decoder.skipFixed(length());
            case FIXED -> decoder.skipFixed(schema.getFixedSize());
            case ENUM -> decoder.readEnum();
            case INT -> decoder.readInt();
            case LONG -> decoder.readLong();
            case BOOLEAN -> decoder.readBoolean();
            case FLOAT -> decoder.readFloat();
            case DOUBLE -> decoder.readDouble();
            case NULL -> decoder.readNull();
        }
    }

    private void collection(Schema item, boolean map, int depth) throws IOException {
        for (long count = decoder.readLong(); count != 0; count = decoder.readLong()) {
            // A negative block count is followed by the block's byte size.
            int expectedRemaining = -1;
            if (count < 0) {
                count = Math.negateExact(count);
                int size = length();
                expectedRemaining = input.available() - size;
            }

            if (count > remainingValues) {
                throw new IOException("Avro collection limit exceeded");
            }

            for (long index = 0; index < count; index++) {
                if (map) {
                    decoder.skipFixed(length());
                }
                value(item, depth + 1);
            }

            if (expectedRemaining >= 0 && input.available() != expectedRemaining) {
                throw new IOException("Invalid Avro block size");
            }
        }
    }

    private int length() throws IOException {
        long size = decoder.readLong();
        if (size < 0 || size > input.available()) {
            throw new IOException("Invalid Avro length");
        }

        return (int) size;
    }
}
