package io.blaster.http;

import java.util.Objects;

import tools.jackson.databind.JsonNode;

import static io.blaster.http.JsonExtraction.DetailReason.*;
import static io.blaster.http.ResponseException.Phase.EXTRACT;
import static io.blaster.http.ResponseException.Reason.CANNOT_EXTRACT_DATA;

/** Typed extraction from a complete HTTP response. */
public final class JsonExtraction<T> {
    public enum DetailReason {
        MISSING, NULL_VALUE, TYPE_MISMATCH, OUT_OF_RANGE, PATH_TYPE_MISMATCH
    }

    public record Detail(DetailReason reason, String path, Class<?> targetType, int segmentIndex) {
    }

    private final JsonPointer pointer;
    private final Class<T> type;

    JsonExtraction(JsonPointer pointer, Class<T> type) {
        this.pointer = pointer;
        this.type = Objects.requireNonNull(type, "type");
        if (type != String.class && type != Boolean.class && type != Integer.class
                && type != Long.class && type != JsonNode.class) {
            throw new IllegalArgumentException("Unsupported JSON extraction type: " + type.getTypeName());
        }
    }

    public T read(RawResponse response) {
        var lookup = pointer.lookup(response);
        return switch (lookup.status()) {
            case FOUND -> type.cast(convert(lookup.tree()));
            case MISSING -> throw failure(MISSING, lookup.segmentIndex());
            case PATH_TYPE_MISMATCH -> throw failure(PATH_TYPE_MISMATCH, lookup.segmentIndex());
        };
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
