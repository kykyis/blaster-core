package io.blaster.http.response;

/** A response-processing failure with a reason and the phase that produced it. */
public final class ResponseException extends RuntimeException {
    public enum Reason {
        INVALID_CHARSET, INVALID_TEXT, UNSUPPORTED_CONTENT_ENCODING, EMPTY_JSON_BODY, INVALID_JSON, DTO_MAPPING_FAILED, CANNOT_EXTRACT_DATA
    }

    public enum Phase {
        DECODE_TEXT, DECODE_JSON, MAP_DTO, EXTRACT
    }

    private final Reason reason;
    private final Phase phase;
    private final JsonExtraction.Detail extractionDetail;

    ResponseException(Reason reason, Phase phase, String message, Throwable cause) {
        this(reason, phase, message, cause, null);
    }

    ResponseException(Reason reason, Phase phase, String message, Throwable cause, JsonExtraction.Detail detail) {
        super(message, cause);
        this.reason = reason;
        this.phase = phase;
        this.extractionDetail = detail;
    }

    public Reason reason() {
        return reason;
    }

    public Phase phase() {
        return phase;
    }

    public JsonExtraction.Detail extractionDetail() {
        return extractionDetail;
    }
}
