package io.blaster.codec;

import io.blaster.spi.Codec;
import io.blaster.spi.CodecProvider;

import com.google.protobuf.GeneratedMessage;
import com.google.protobuf.GeneratedMessageLite;
import com.google.protobuf.MessageLite;

public final class ProtobufCodecProvider implements CodecProvider {
    @Override
    public String id() {
        return "protobuf";
    }

    @Override
    public <T> Codec.Format<T> format(Class<T> type) {
        if (!GeneratedMessage.class.isAssignableFrom(type) && !GeneratedMessageLite.class.isAssignableFrom(type)) {
            throw new IllegalArgumentException("Expected a generated protobuf message");
        }

        // Generated classes expose the default instance through a static method.
        var messageType = type.asSubclass(MessageLite.class);
        var parser = defaultInstance(messageType).getParserForType();
        return new Codec.Format<>(type, (value, output) -> {
            var message = messageType.cast(value);
            if (!message.isInitialized()) {
                throw new IllegalArgumentException("Incomplete protobuf message");
            }

            message.writeTo(output);
        }, bytes -> type.cast(parser.parseFrom(bytes)));
    }

    private static MessageLite defaultInstance(Class<? extends MessageLite> type) {
        try {
            return type.cast(type.getMethod("getDefaultInstance").invoke(null));
        } catch (ReflectiveOperationException failure) {
            throw new IllegalArgumentException("Cannot resolve protobuf message type");
        }
    }
}
