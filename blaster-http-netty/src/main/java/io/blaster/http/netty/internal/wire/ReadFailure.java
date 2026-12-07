package io.blaster.http.netty.internal.wire;

import io.blaster.http.transport.TransportFailure;

public final class ReadFailure extends RuntimeException {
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

    public TransportFailure.Reason reason() {
        return reason;
    }

    public TransportFailure.BodyLimit bodyLimit() {
        return bodyLimit;
    }
}
