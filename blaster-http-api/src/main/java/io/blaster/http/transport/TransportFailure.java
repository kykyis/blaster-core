package io.blaster.http.transport;

import java.util.Objects;

public record TransportFailure(Reason reason, Phase phase, Throwable cause, BodyLimit bodyLimit) {
    public enum Reason {
        CONNECT_FAILED, RESPONSE_INCOMPLETE, INVALID_HTTP_RESPONSE, UNSUPPORTED_PROTOCOL_SWITCH, RESPONSE_TOO_LARGE, WRITE_FAILED, DNS_FAILED, CONNECT_TIMEOUT, TRANSPORT_CLOSED, TIMEOUT, CANCELLED, POOL_QUEUE_FULL, ORIGIN_LIMIT_REACHED, TLS_HANDSHAKE_FAILED, TLS_HANDSHAKE_TIMEOUT
    }

    public enum Phase {
        ACQUIRE, DNS, CONNECT, TLS, WRITE, READ
    }

    public record BodyLimit(int limitBytes, Long declaredBytes, Long observedBytes) {
        public BodyLimit {
            if (limitBytes < 1 || (declaredBytes == null) == (observedBytes == null)
                    || (declaredBytes == null ? observedBytes : declaredBytes) <= limitBytes) {
                throw new IllegalArgumentException("Expected one body size larger than a positive limit");
            }
        }
    }

    public TransportFailure(Reason reason, Phase phase, Throwable cause) {
        this(reason, phase, cause, null);
    }

    public TransportFailure {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(phase, "phase");
    }
}
