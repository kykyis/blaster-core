package io.blaster.spi;

/** Payload-free failure. Provider exceptions can contain the entire input. */
public final class CodecException extends IllegalArgumentException {
    public enum Reason {
        CONFIGURATION, TYPE, ENCODE, DECODE, INPUT_LIMIT, OUTPUT_LIMIT
    }

    private final Reason reason;

    public CodecException(String id, Reason reason) {
        super("Codec " + id + ": " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
