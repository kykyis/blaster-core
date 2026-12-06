package io.blaster.http.transport;

import java.util.Objects;

public record TransportFailure(Reason reason, Phase phase, Throwable cause) {
    public enum Reason {
        CONNECT_FAILED, RESPONSE_INCOMPLETE, INVALID_HTTP_RESPONSE
    }

    public enum Phase {
        CONNECT, READ
    }

    public TransportFailure {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(phase, "phase");
    }
}
