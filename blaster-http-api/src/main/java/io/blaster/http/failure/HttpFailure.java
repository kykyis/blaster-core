package io.blaster.http.failure;

import java.util.Objects;

import io.blaster.api.failure.Failure;
import io.blaster.http.response.RawResponse;
import io.blaster.http.transport.TransportFailure;

/** The original HTTP failure, including the complete response when available. */
public record HttpFailure(Failure failure) {
    public HttpFailure {
        Objects.requireNonNull(failure, "failure");
    }

    public String reason() {
        return failure.reason();
    }

    public Failure.Phase phase() {
        return failure.phase();
    }

    public RawResponse rawResponse() {
        return failure.detail() instanceof ResponseDetail detail ? detail.rawResponse() : null;
    }

    public TransportFailure transportFailure() {
        return failure.detail() instanceof TransportFailure detail ? detail : null;
    }

    public record ResponseDetail(RawResponse rawResponse) {
        public ResponseDetail {
            Objects.requireNonNull(rawResponse, "rawResponse");
        }
    }
}
