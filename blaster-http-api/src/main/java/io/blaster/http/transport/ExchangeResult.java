package io.blaster.http.transport;

import java.util.Objects;

import io.blaster.http.response.RawResponse;

public sealed interface ExchangeResult {
    record Success(RawResponse response) implements ExchangeResult {
        public Success {
            Objects.requireNonNull(response, "response");
        }
    }

    record Failed(TransportFailure failure) implements ExchangeResult {
        public Failed {
            Objects.requireNonNull(failure, "failure");
        }
    }
}
