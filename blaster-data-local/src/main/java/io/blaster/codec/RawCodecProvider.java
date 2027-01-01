package io.blaster.codec;

import io.blaster.spi.Codec;
import io.blaster.spi.CodecProvider;

public final class RawCodecProvider implements CodecProvider {
    @Override
    public String id() {
        return "raw";
    }

    @Override
    public <T> Codec.Format<T> format(Class<T> type) {
        if (type != byte[].class) {
            throw new IllegalArgumentException("Raw requires byte[]");
        }

        // Codec already owns the decode input and copies the encoded output.
        return new Codec.Format<>(type, (value, output) -> output.write(byte[].class.cast(value)), type::cast);
    }
}
