package io.blaster.spi;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import io.blaster.spi.CodecException.Reason;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CodecTest {
    private static final Codec.Format<String> TEXT = new Codec.Format<>(String.class,
            (value, output) -> output.write(value.getBytes(StandardCharsets.UTF_8)),
            bytes -> new String(bytes, StandardCharsets.UTF_8));

    @Test
    void acceptsExactByteLimitsAndRejectsOversizeInputBeforeParsing() {
        var codec = new Codec<>("text", TEXT, 2, 2);
        assertEquals("é", codec.decode(codec.encode("é")));
        assertEquals(Reason.OUTPUT_LIMIT, assertThrows(CodecException.class, () -> codec.encode("é!")).reason());

        var empty = new Codec<>("empty", new Codec.Format<>(String.class, TEXT.writer(), bytes -> {
            throw new IllegalStateException("Must not parse");
        }), 0, 0);

        assertEquals(Reason.INPUT_LIMIT, assertThrows(CodecException.class, () -> empty.decode(new byte[1])).reason());
        assertEquals(Reason.CONFIGURATION,
                assertThrows(CodecException.class, () -> new Codec<>("text", TEXT, -1, 0)).reason());
    }

    @Test
    void neverPublishesPartialOutputAfterCaughtOverflow() {
        var format = new Codec.Format<>(String.class, (value, output) -> {
            output.write(1);
            try {
                output.write(2);
            } catch (IOException expected) {
                return;
            }
            throw new AssertionError("Expected a bounded stream");
        }, TEXT.reader());

        var codec = new Codec<>("limited", format, 2, 1);
        assertEquals(Reason.OUTPUT_LIMIT, assertThrows(CodecException.class, () -> codec.encode("x")).reason());
    }

    @Test
    void checksRuntimeTypesAndHidesCallbackFailures() {
        var codec = new Codec<>("custom", new Codec.Format<>(String.class, (value, output) -> {
            throw new IOException(value);
        }, bytes -> {
            throw new IllegalArgumentException("secret");
        }), 8, 8);

        var mismatch = assertThrows(CodecException.class, () -> encodeForeignValue(codec));
        assertEquals(Reason.TYPE, mismatch.reason());

        var write = assertThrows(CodecException.class, () -> codec.encode("secret"));
        var read = assertThrows(CodecException.class, () -> codec.decode(new byte[0]));
        assertEquals("Codec custom: ENCODE", write.getMessage());
        assertEquals("Codec custom: DECODE", read.getMessage());
        assertNull(write.getCause());
        assertNull(read.getCause());
    }

    private static void encodeForeignValue(Codec<?> codec) throws ReflectiveOperationException {
        try {
            Codec.class.getMethod("encode", Object.class).invoke(codec, 42);
        } catch (java.lang.reflect.InvocationTargetException failure) {
            throw (CodecException) failure.getCause();
        }
    }
}
