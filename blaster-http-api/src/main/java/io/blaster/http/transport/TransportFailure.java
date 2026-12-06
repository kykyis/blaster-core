package io.blaster.http.transport;

import java.util.Objects;

public record TransportFailure(Reason reason, Phase phase, Throwable cause) {
    public enum Reason {
        CONNECT_FAILED
    }

    public enum Phase {
        CONNECT
    }

    public TransportFailure {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(phase, "phase");
    }
}
