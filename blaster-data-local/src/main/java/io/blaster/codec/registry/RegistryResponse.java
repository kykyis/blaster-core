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
    private static final int SUBJECT_NOT_FOUND = 40401;
    private static final int VERSION_NOT_FOUND = 40402;
    private static final int SCHEMA_NOT_FOUND = 40403;

    enum Lookup {
        ID, SUBJECT_VERSION
    }

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private RegistryResponse() {
    }

    static Reason classifyNotFound(byte[] bytes, Lookup lookup) {
        int code;
        try {
            code = positiveInt(json(bytes).path("error_code"));
        } catch (RegistryException invalidBody) {
            return Reason.HTTP_STATUS;
        }

        boolean missing = switch (lookup) {
            case ID -> code == SCHEMA_NOT_FOUND;
            case SUBJECT_VERSION -> code == SUBJECT_NOT_FOUND || code == VERSION_NOT_FOUND;
        };

        return missing ? Reason.NOT_FOUND : Reason.HTTP_STATUS;
    }

    static RegisteredWriter select(byte[] bytes, String subject, int version) {
        var response = envelope(bytes);
        if (!response.path("subject").isString() || !subject.equals(response.path("subject").stringValue())
                || positiveInt(response.path("version")) != version) {
            throw new RegistryException(Reason.INVALID_SCHEMA);
        }

        try {
            return new RegisteredWriter(positiveInt(response.path("id")), schema(response));
        } catch (RuntimeException | StackOverflowError failure) {
            throw new RegistryException(Reason.INVALID_SCHEMA);
        }
    }

    private static int positiveInt(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() <= 0) {
            throw new RegistryException(Reason.INVALID_SCHEMA);
        }

        return value.intValue();
    }

    static Schema parse(byte[] bytes) {
        return schema(envelope(bytes));
    }

    private static JsonNode envelope(byte[] bytes) {
        var response = json(bytes);
        checkFormat(response);
        return response;
    }

    private static JsonNode json(byte[] bytes) {
        try {
            var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
            return JSON.readTree(text.toString());
        } catch (Exception failure) {
            throw new RegistryException(Reason.INVALID_SCHEMA);
        }
    }

    private static Schema schema(JsonNode response) {
        try {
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
