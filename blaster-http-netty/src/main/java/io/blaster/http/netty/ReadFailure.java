package io.blaster.http.netty;

import io.blaster.http.transport.TransportFailure;

final class ReadFailure extends RuntimeException {
    private final TransportFailure.Reason reason;

    ReadFailure(TransportFailure.Reason reason, Throwable cause) {
        super(reason.name(), cause);
        this.reason = reason;
    }

    TransportFailure.Reason reason() {
        return reason;
    }
}
