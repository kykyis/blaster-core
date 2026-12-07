package io.blaster.http.response;

import java.util.function.Supplier;

import tools.jackson.databind.JsonNode;

final class JsonBody {
    private volatile Parsed parsed;

    JsonNode get(Supplier<JsonNode> parser) {
        Parsed result = parsed;
        if (result == null) {
            result = parseOnce(parser);
        }
        if (result.failure() != null) {
            var failure = result.failure();
            throw new ResponseException(failure.reason(), failure.phase(), failure.getMessage(), failure.getCause());
        }
        return result.tree();
    }

    private synchronized Parsed parseOnce(Supplier<JsonNode> parser) {
        if (parsed == null) {
            try {
                parsed = new Parsed(parser.get(), null);
            } catch (ResponseException failure) {
                parsed = new Parsed(null, failure);
            }
        }
        return parsed;
    }

    private record Parsed(JsonNode tree, ResponseException failure) {
    }
}
