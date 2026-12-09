package io.blaster.api.data;

import java.util.Objects;

/**
 * Safe source metadata for a failed read. Record, line, and field can be null when unavailable.
 * The source label and detail must omit record contents and sensitive settings.
 */
public record SourceDiagnostic(String source, Long record, Long line, String field, String detail) {
    public SourceDiagnostic {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(detail, "detail");
    }

    public String message() {
        var location = record != null ? "record " + record : line != null ? "line " + line : "header";
        if (field != null) {
            location += (record == null && line == null ? " field " : ", field ") + field;
        }
        return source + " (" + location + "): " + detail;
    }
}
