package io.blaster.http.response;

import java.util.Objects;

import io.blaster.api.check.Check;
import io.blaster.api.check.CheckResult;

import tools.jackson.databind.JsonNode;

import static io.blaster.http.response.JsonLookup.Status.FOUND;
import static io.blaster.http.response.JsonLookup.Status.MISSING;

public final class JsonChecks {
    public enum DetailReason {
        MISSING, PATH_TYPE_MISMATCH, UNEXPECTED_VALUE, VALUE_MISMATCH
    }

    public record Detail(DetailReason reason, String path, int segmentIndex) {
    }

    private JsonChecks() {
    }

    public static Check<RawResponse> exists(JsonPointer path) {
        Objects.requireNonNull(path, "path");
        return response -> {
            var lookup = path.lookup(response);
            return lookup.status() == FOUND ? CheckResult.pass() : lookupFailure(path, lookup);
        };
    }

    public static Check<RawResponse> notExists(JsonPointer path) {
        Objects.requireNonNull(path, "path");
        return response -> {
            var lookup = path.lookup(response);
            return switch (lookup.status()) {
                case MISSING -> CheckResult.pass();
                case FOUND -> fail(DetailReason.UNEXPECTED_VALUE, path, lookup);
                case PATH_TYPE_MISMATCH -> lookupFailure(path, lookup);
            };
        };
    }

    public static Check<RawResponse> equalTo(JsonPointer path, JsonNode expected) {
        return comparison(path, expected, true);
    }

    public static Check<RawResponse> notEqualTo(JsonPointer path, JsonNode expected) {
        return comparison(path, expected, false);
    }

    private static Check<RawResponse> comparison(JsonPointer path, JsonNode expected, boolean equal) {
        Objects.requireNonNull(path, "path");
        JsonNode snapshot = Objects.requireNonNull(expected, "expected").deepCopy();
        return response -> {
            var lookup = path.lookup(response);
            if (lookup.status() != FOUND) {
                return lookupFailure(path, lookup);
            }
            return sameValue(lookup.tree(), snapshot) == equal
                    ? CheckResult.pass()
                    : fail(DetailReason.VALUE_MISMATCH, path, lookup);
        };
    }

    private static CheckResult lookupFailure(JsonPointer path, JsonLookup lookup) {
        var reason = lookup.status() == MISSING ? DetailReason.MISSING : DetailReason.PATH_TYPE_MISMATCH;
        return fail(reason, path, lookup);
    }

    private static CheckResult fail(DetailReason reason, JsonPointer path, JsonLookup lookup) {
        return CheckResult.fail(new Detail(reason, path.expression(), lookup.segmentIndex()));
    }

    private static boolean sameValue(JsonNode actual, JsonNode expected) {
        if (actual.isNumber() && expected.isNumber()) {
            return actual.decimalValue().compareTo(expected.decimalValue()) == 0;
        }
        if (actual.isArray() && expected.isArray()) {
            return sameArray(actual, expected);
        }
        if (actual.isObject() && expected.isObject()) {
            return sameObject(actual, expected);
        }
        return actual.equals(expected);
    }

    private static boolean sameArray(JsonNode actual, JsonNode expected) {
        if (actual.size() != expected.size()) {
            return false;
        }

        for (int i = 0; i < actual.size(); i++) {
            if (!sameValue(actual.get(i), expected.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameObject(JsonNode actual, JsonNode expected) {
        if (actual.size() != expected.size()) {
            return false;
        }

        for (var entry : actual.properties()) {
            var other = expected.get(entry.getKey());
            if (other == null || !sameValue(entry.getValue(), other)) {
                return false;
            }
        }
        return true;
    }

}
