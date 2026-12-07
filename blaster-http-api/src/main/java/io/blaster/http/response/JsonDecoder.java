package io.blaster.http.response;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

import static io.blaster.http.response.ResponseException.Phase.DECODE_JSON;
import static io.blaster.http.response.ResponseException.Phase.MAP_DTO;
import static io.blaster.http.response.ResponseException.Reason.DTO_MAPPING_FAILED;
import static io.blaster.http.response.ResponseException.Reason.EMPTY_JSON_BODY;
import static io.blaster.http.response.ResponseException.Reason.INVALID_JSON;

final class JsonDecoder {
    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    private JsonDecoder() {
    }

    static JsonNode decode(RawResponse response) {
        response.requireIdentityEncoding(DECODE_JSON);
        var decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try (var reader = new InputStreamReader(response.openJsonBody(), decoder)) {
            JsonNode tree = MAPPER.readTree(reader);
            if (tree.isMissingNode()) {
                throw new ResponseException(EMPTY_JSON_BODY, DECODE_JSON, "Response body contains no JSON value", null);
            }
            return tree;
        } catch (JacksonException | IOException cause) {
            throw new ResponseException(INVALID_JSON, DECODE_JSON, "Invalid UTF-8 JSON response body", cause);
        }
    }

    static <T> T map(JsonNode tree, Class<T> type) {
        if (tree.isNull()) {
            throw new ResponseException(DTO_MAPPING_FAILED, MAP_DTO,
                    "Cannot map a JSON null to " + type.getTypeName(), null);
        }
        try {
            // Jackson can return the input node directly for tree targets.
            if (type.isInstance(tree) && JsonNode.class.isAssignableFrom(type)) {
                return type.cast(tree.deepCopy());
            }
            return MAPPER.treeToValue(tree, type);
        } catch (JacksonException | IllegalArgumentException cause) {
            throw new ResponseException(DTO_MAPPING_FAILED, MAP_DTO,
                    "Cannot map the JSON response to " + type.getTypeName(), cause);
        }
    }
}
