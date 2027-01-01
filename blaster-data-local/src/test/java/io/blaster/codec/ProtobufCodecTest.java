package io.blaster.codec;

import io.blaster.bootstrap.CodecCatalog;
import io.blaster.spi.CodecException;
import io.blaster.spi.CodecException.Reason;

import com.google.protobuf.DynamicMessage;
import com.google.protobuf.StringValue;
import com.google.protobuf.Timestamp;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProtobufCodecTest {
    private final CodecCatalog codecs = CodecCatalog.discover(getClass().getClassLoader());

    @Test
    void generatedParserReadsUnframedBytesAndCodecReadsGeneratedOutput() throws Exception {
        var codec = codecs.require("protobuf", StringValue.class, 5, 5);
        var value = StringValue.of("abc");

        var bytes = codec.encode(value);

        assertArrayEquals(new byte[]{10, 3, 97, 98, 99}, bytes);
        assertEquals(value, StringValue.parser().parseFrom(bytes));
        assertEquals(value, codec.decode(value.toByteArray()));
        assertEquals(StringValue.getDefaultInstance(), codec.decode(new byte[0]));
    }

    @Test
    void bindsParserToEachGeneratedClassAndRejectsDynamicMessages() {
        var codec = codecs.require("protobuf", Timestamp.class, 16, 16);
        var stamp = Timestamp.newBuilder().setSeconds(42).build();

        assertEquals(stamp, codec.decode(codec.encode(stamp)));
        assertThrows(CodecException.class, () -> codecs.require("protobuf", DynamicMessage.class, 16, 16));
    }

    @Test
    void rejectsTruncatedFieldsAndEnforcesByteLimits() {
        var codec = codecs.require("protobuf", StringValue.class, 3, 3);
        var truncated = new byte[]{10, 2, 97};

        var failure = assertThrows(CodecException.class, () -> codec.decode(truncated));

        assertEquals(Reason.DECODE, failure.reason());
        assertEquals("Codec protobuf: DECODE", failure.getMessage());
        assertNull(failure.getCause());
        assertEquals(Reason.INPUT_LIMIT, assertThrows(CodecException.class, () -> codec.decode(new byte[4])).reason());
        assertEquals(Reason.OUTPUT_LIMIT,
                assertThrows(CodecException.class, () -> codec.encode(StringValue.of("ab"))).reason());
    }
}
