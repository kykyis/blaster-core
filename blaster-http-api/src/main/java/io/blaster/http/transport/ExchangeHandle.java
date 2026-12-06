package io.blaster.http.transport;

import java.util.Objects;
import java.util.concurrent.CompletionStage;

/** A read-only view of the adapter-owned result and its separate cancellation command. */
public record ExchangeHandle(CompletionStage<ExchangeResult> result, Runnable cancellation) {
    public ExchangeHandle {
        result = Objects.requireNonNull(result, "result").toCompletableFuture().minimalCompletionStage();
        Objects.requireNonNull(cancellation, "cancellation");
    }

    /** Requests cancellation. An adapter must settle the result even when cancellation races completion. */
    public void cancel() {
        cancellation.run();
    }
}
