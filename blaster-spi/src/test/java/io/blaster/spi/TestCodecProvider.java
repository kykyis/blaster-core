package io.blaster.spi;

import java.nio.charset.StandardCharsets;

public final class TestCodecProvider implements CodecProvider {
    @Override
    public String id() {
        return "test-utf8";
    }

    @Override
    public <T> Codec.Format<T> format(Class<T> type) {
        if (type != String.class) {
            throw new IllegalArgumentException("Only strings are supported");
        }

        return new Codec.Format<>(type,
                (value, output) -> output.write(((String) value).getBytes(StandardCharsets.UTF_8)),
                bytes -> type.cast(new String(bytes, StandardCharsets.UTF_8)));
    }
}
