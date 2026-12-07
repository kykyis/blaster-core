package io.blaster.http.response;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import tools.jackson.databind.JsonNode;

import static io.blaster.http.response.JsonLookup.Status.*;

/** A compiled JSON Pointer in the RFC 6901 string form. */
public final class JsonPointer {
    private static final long OUT_OF_RANGE = (long) Integer.MAX_VALUE + 1;
    private final String expression;
    private final List<String> segments;

    private JsonPointer(String expression, List<String> segments) {
        this.expression = expression;
        this.segments = List.copyOf(segments);
    }

    public static JsonPointer jsonPointer(String expression) {
        Objects.requireNonNull(expression, "expression");
        if (expression.isEmpty()) {
            return new JsonPointer(expression, List.of());
        }
        if (expression.charAt(0) != '/') {
            throw invalid(0, "Expected '/' at the start of the pointer");
        }
        var segments = new ArrayList<String>();
        var segment = new StringBuilder();
        for (int position = 1; position < expression.length(); position++) {
            char current = expression.charAt(position);
            if (current == '/') {
                segments.add(segment.toString());
                segment.setLength(0);
            } else if (current == '~') {
                segment.append(unescape(expression, position));
                position++;
            } else {
                segment.append(current);
            }
        }
        segments.add(segment.toString());
        return new JsonPointer(expression, segments);
    }

    public JsonLookup lookup(RawResponse response) {
        Objects.requireNonNull(response, "response");
        JsonNode node = response.jsonTree();
        for (int position = 0; position < segments.size(); position++) {
            String segment = segments.get(position);
            if (node.isObject()) {
                node = node.get(segment);
            } else if (node.isArray()) {
                long index = arrayIndex(segment);
                if (index < 0) {
                    return new JsonLookup(PATH_TYPE_MISMATCH, null, position);
                }
                node = index >= node.size() ? null : node.get((int) index);
            } else {
                return new JsonLookup(PATH_TYPE_MISMATCH, null, position);
            }
            if (node == null) {
                return new JsonLookup(MISSING, null, position);
            }
        }
        return new JsonLookup(FOUND, node, -1);
    }

    public <T> JsonExtraction<T> extract(Class<T> type) {
        return new JsonExtraction<>(this, type);
    }

    private static long arrayIndex(String segment) {
        if (segment.isEmpty() || segment.length() > 1 && segment.charAt(0) == '0') {
            return -1;
        }
        long index = 0;
        for (int i = 0; i < segment.length(); i++) {
            int digit = segment.charAt(i) - '0';
            if (digit < 0 || digit > 9) {
                return -1;
            }
            index = Math.min(OUT_OF_RANGE, index * 10 + digit);
        }
        return index;
    }

    private static char unescape(String expression, int position) {
        if (position + 1 == expression.length()) {
            throw invalid(position, "Incomplete '~' escape");
        }
        return switch (expression.charAt(position + 1)) {
            case '0' -> '~';
            case '1' -> '/';
            default -> throw invalid(position, "Expected '~0' or '~1'");
        };
    }

    private static IllegalArgumentException invalid(int position, String reason) {
        return new IllegalArgumentException("Invalid JSON Pointer at position " + position + ": " + reason);
    }

    public String expression() {
        return expression;
    }

    List<String> segments() {
        return segments;
    }
}
