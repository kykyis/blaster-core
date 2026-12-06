package io.blaster.http;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static io.blaster.http.ResponseException.Phase.DECODE_JSON;
import static io.blaster.http.ResponseException.Reason.EMPTY_JSON_BODY;
import static io.blaster.http.ResponseException.Reason.INVALID_JSON;

final class JsonDecoder {
    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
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
}
