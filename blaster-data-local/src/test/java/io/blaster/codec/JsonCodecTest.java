package io.blaster.codec;

import java.nio.charset.StandardCharsets;

import io.blaster.bootstrap.CodecCatalog;
import io.blaster.spi.CodecException;
import io.blaster.spi.CodecException.Reason;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JsonCodecTest {
    private final CodecCatalog codecs = CodecCatalog.discover(getClass().getClassLoader());

    record Order(String name, int count) {
    }

    @Test
    void writesUtf8AndRoundTripsAnExplicitDto() {
        var order = new Order("café", 7);
        var expected = "{\"name\":\"café\",\"count\":7}".getBytes(StandardCharsets.UTF_8);
        var codec = codecs.require("json", Order.class, expected.length, expected.length);

        var bytes = codec.encode(order);

        assertArrayEquals(expected, bytes);
        assertEquals(order, codec.decode(bytes));
        assertThrows(CodecException.class, () -> codecs.require("json", Object.class, 1, 1));
    }

    @Test
    void preservesLimitCategoryThroughJackson() {
        var codec = codecs.require("json", Order.class, 1, 1);

        var failure = assertThrows(CodecException.class, () -> codec.encode(new Order("secret", 7)));
        assertEquals(Reason.OUTPUT_LIMIT, failure.reason());
        assertNull(failure.getCause());
    }

    @Test
    void rejectsMalformedTextWrongTypesAndTrailingDataWithoutPayload() {
        var valid = "{\"name\":\"secret\",\"count\":7}";
        var corrupt = valid.getBytes(StandardCharsets.UTF_8);
        corrupt[valid.indexOf("secret")] = (byte) 0xff;

        assertInvalid(corrupt);
        assertInvalid(valid.replace("\"secret\"", "1").getBytes(StandardCharsets.UTF_8));
        assertInvalid(valid.getBytes(StandardCharsets.UTF_16));
        assertInvalid(valid.substring(0, valid.length() - 1).getBytes(StandardCharsets.UTF_8));
        assertInvalid(valid.replace("7", "\"7\"").getBytes(StandardCharsets.UTF_8));
        assertInvalid((valid + " true").getBytes(StandardCharsets.UTF_8));
        assertInvalid("null".getBytes(StandardCharsets.UTF_8));
    }

    private void assertInvalid(byte[] bytes) {
        var codec = codecs.require("json", Order.class, 256, 256);
        var failure = assertThrows(CodecException.class, () -> codec.decode(bytes));

        assertEquals(Reason.DECODE, failure.reason());
        assertEquals("Codec json: DECODE", failure.getMessage());
        assertNull(failure.getCause());
        assertEquals(0, failure.getSuppressed().length);
    }
}
