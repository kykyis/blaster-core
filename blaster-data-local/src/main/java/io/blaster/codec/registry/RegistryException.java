package io.blaster.codec.registry;

/** Safe to report without the request URI, response body or dependency exception. */
public final class RegistryException extends IllegalArgumentException {
    public enum Reason {
        CONFIGURATION, NOT_FOUND, TIMEOUT, CANCELLED, TRANSPORT, HTTP_STATUS, INVALID_SCHEMA, SHORT_HEADER, UNKNOWN_MAGIC, UNKNOWN_ID, INCOMPATIBLE_SCHEMA
    }

    private final Reason reason;

    RegistryException(Reason reason) {
        super("Schema Registry: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
