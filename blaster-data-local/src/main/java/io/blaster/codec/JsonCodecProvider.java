package io.blaster.codec;

import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;

import io.blaster.spi.Codec;
import io.blaster.spi.CodecProvider;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

public final class JsonCodecProvider implements CodecProvider {
    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .withCoercionConfig(LogicalType.Enum, config -> config
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail))
            .withCoercionConfig(LogicalType.Textual, config -> config
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
            .build();

    @Override
    public String id() {
        return "json";
    }

    @Override
    public <T> Codec.Format<T> format(Class<T> type) {
        if (type == Object.class || type == Void.class || type.isPrimitive()
                || (!type.isArray() && Modifier.isAbstract(type.getModifiers()))
                || type.getTypeParameters().length != 0) {
            throw new IllegalArgumentException("JSON requires a concrete value type");
        }

        var writer = MAPPER.writerFor(type);
        var reader = MAPPER.readerFor(type);
        return new Codec.Format<>(type, (value, output) -> writer.writeValue(output, value), bytes -> {
            // Jackson's byte input also accepts UTF-16 and UTF-32.
            var decoder = StandardCharsets.UTF_8.newDecoder();
            try (var input = new InputStreamReader(new ByteArrayInputStream(bytes), decoder)) {
                return reader.readValue(input);
            }
        });
    }
}
