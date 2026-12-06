package io.blaster.http.transport;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

public record ExchangeHandle(CompletableFuture<ExchangeResult> result, Runnable cancellation) {
    public ExchangeHandle {
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(cancellation, "cancellation");
    }

    public void cancel() {
        cancellation.run();
    }
}
