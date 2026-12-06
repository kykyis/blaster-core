package io.blaster.http;

/** A response-processing failure with a reason and the phase that produced it. */
public final class ResponseException extends RuntimeException {
    public enum Reason {
        INVALID_CHARSET, INVALID_TEXT, UNSUPPORTED_CONTENT_ENCODING, EMPTY_JSON_BODY, INVALID_JSON
    }

    public enum Phase {
        DECODE_TEXT, DECODE_JSON
    }

    private final Reason reason;
    private final Phase phase;

    ResponseException(Reason reason, Phase phase, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
        this.phase = phase;
    }

    public Reason reason() {
        return reason;
    }

    public Phase phase() {
        return phase;
    }
}
