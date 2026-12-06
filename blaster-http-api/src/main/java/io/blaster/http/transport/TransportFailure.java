package io.blaster.http.transport;

import java.util.Objects;

public record TransportFailure(Reason reason, Phase phase, Throwable cause) {
    public enum Reason {
        CONNECT_FAILED, RESPONSE_INCOMPLETE, INVALID_HTTP_RESPONSE, UNSUPPORTED_PROTOCOL_SWITCH, RESPONSE_TOO_LARGE, WRITE_FAILED, DNS_FAILED, CONNECT_TIMEOUT, TRANSPORT_CLOSED, TIMEOUT, CANCELLED, POOL_QUEUE_FULL, TLS_HANDSHAKE_FAILED, TLS_HANDSHAKE_TIMEOUT
    }

    public enum Phase {
        ACQUIRE, DNS, CONNECT, TLS, WRITE, READ
    }

    public TransportFailure {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(phase, "phase");
    }
}
