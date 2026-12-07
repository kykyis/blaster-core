package io.blaster.http.response;

import java.util.Objects;

import tools.jackson.databind.JsonNode;

import static io.blaster.http.response.JsonExtraction.DetailReason.*;
import static io.blaster.http.response.ResponseException.Phase.EXTRACT;
import static io.blaster.http.response.ResponseException.Reason.CANNOT_EXTRACT_DATA;

/** Typed extraction from a complete HTTP response. */
public final class JsonExtraction<T> {
    public enum DetailReason {
        MISSING, NULL_VALUE, TYPE_MISMATCH, OUT_OF_RANGE, PATH_TYPE_MISMATCH
    }

    public record Detail(DetailReason reason, String path, Class<?> targetType, int segmentIndex) {
    }

    private final JsonPointer pointer;
    private final Class<T> type;
    private final boolean hasFallback;
    private final T fallback;

    JsonExtraction(JsonPointer pointer, Class<T> type) {
        this(pointer, type, false, null);
    }

    private JsonExtraction(JsonPointer pointer, Class<T> type, boolean hasFallback, T fallback) {
        this.pointer = pointer;
        this.type = Objects.requireNonNull(type, "type");
        if (type != String.class && type != Boolean.class && type != Integer.class
                && type != Long.class && type != JsonNode.class) {
            throw new IllegalArgumentException("Unsupported JSON extraction type: " + type.getTypeName());
        }
        this.hasFallback = hasFallback;
        this.fallback = copyValue(type.cast(fallback));
    }

    public JsonExtraction<T> orElse(T value) {
        return new JsonExtraction<>(pointer, type, true, value);
    }

    public T read(RawResponse response) {
        var lookup = pointer.lookup(response);
        return switch (lookup.status()) {
            case FOUND -> type.cast(convert(lookup.tree()));
            case MISSING -> missingValue(lookup.segmentIndex());
            case PATH_TYPE_MISMATCH -> throw failure(PATH_TYPE_MISMATCH, lookup.segmentIndex());
        };
    }

    private T missingValue(int segmentIndex) {
        if (hasFallback) {
            return copyValue(fallback);
        }
        throw failure(MISSING, segmentIndex);
    }

    private T copyValue(T value) {
        return value instanceof JsonNode node ? type.cast(node.deepCopy()) : value;
    }

    private Object convert(JsonNode node) {
        if (type == JsonNode.class) {
            return node.deepCopy();
        }
        if (node.isNull()) {
            throw failure(NULL_VALUE, -1);
        }
        if (type == String.class && node.isString()) {
            return node.stringValue();
        }
        if (type == Boolean.class && node.isBoolean()) {
            return node.booleanValue();
        }
        if ((type == Integer.class || type == Long.class) && node.isIntegralNumber()) {
            if (type == Integer.class && node.canConvertToInt()) {
                return node.intValue();
            }
            if (type == Long.class && node.canConvertToLong()) {
                return node.longValue();
            }
            throw failure(OUT_OF_RANGE, -1);
        }
        throw failure(TYPE_MISMATCH, -1);
    }

    private ResponseException failure(DetailReason reason, int segmentIndex) {
        var detail = new Detail(reason, pointer.expression(), type, segmentIndex);
        String message = "Cannot extract JSON Pointer '" + pointer.expression() + "' as "
                + type.getTypeName() + ": " + reason;
        return new ResponseException(CANNOT_EXTRACT_DATA, EXTRACT, message, null, detail);
    }
}
