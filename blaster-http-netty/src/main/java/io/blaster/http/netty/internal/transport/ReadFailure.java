package io.blaster.http.netty.internal.transport;

import io.blaster.http.transport.TransportFailure;

final class ReadFailure extends RuntimeException {
    private final TransportFailure.Reason reason;
    private final TransportFailure.BodyLimit bodyLimit;

    ReadFailure(TransportFailure.Reason reason, Throwable cause) {
        this(reason, cause, null);
    }

    ReadFailure(TransportFailure.Reason reason, Throwable cause, TransportFailure.BodyLimit bodyLimit) {
        super(reason.name(), cause);
        this.reason = reason;
        this.bodyLimit = bodyLimit;
    }

    TransportFailure.Reason reason() {
        return reason;
    }

    TransportFailure.BodyLimit bodyLimit() {
        return bodyLimit;
    }
}
