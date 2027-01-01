package io.blaster.codec.registry;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import io.blaster.codec.registry.RegistryException.Reason;

import org.apache.avro.Schema;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class RegistryResponse {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private RegistryResponse() {
    }

    static Schema parse(byte[] bytes) {
        try {
            var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
            var response = JSON.readTree(text.toString());
            checkFormat(response);

            String definition = response.required("schema").stringValue();
            if (!JSON.readTree(definition).isObject()) {
                throw new RegistryException(Reason.INVALID_SCHEMA);
            }

            var schema = new Schema.Parser().parse(definition);
            if (schema.getType() != Schema.Type.RECORD) {
                throw new RegistryException(Reason.INVALID_SCHEMA);
            }

            return schema;
        } catch (Exception | StackOverflowError failure) {
            throw new RegistryException(Reason.INVALID_SCHEMA);
        }
    }

    private static void checkFormat(JsonNode response) {
        if (response.has("schemaType") && !"AVRO".equals(response.get("schemaType").stringValue())) {
            throw new RegistryException(Reason.INVALID_SCHEMA);
        }

        var references = response.get("references");
        if (references != null && (!references.isArray() || !references.isEmpty())) {
            throw new RegistryException(Reason.INVALID_SCHEMA);
        }
    }
}
