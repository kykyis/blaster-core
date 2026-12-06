package io.blaster.core;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

public final class RunHandle {
    private final CompletableFuture<RunOutcome> outcome = new CompletableFuture<>();
    private final CompletionStage<RunOutcome> publicOutcome = outcome.minimalCompletionStage();
    private final CompletableFuture<Void> cleanup = new CompletableFuture<>();
    private final CompletionStage<Void> publicCleanup = cleanup.minimalCompletionStage();

    private final Runnable requestStop;

    RunHandle(Runnable requestStop) {
        this.requestStop = requestStop;
    }

    public CompletionStage<RunOutcome> stop() {
        requestStop.run();
        return publicOutcome;
    }

    public CompletionStage<RunOutcome> outcome() {
        return publicOutcome;
    }

    public CompletionStage<Void> cleanup() {
        return publicCleanup;
    }

    void finish(RunOutcome result) {
        if (result.cleanupFailures().isEmpty()) {
            cleanup.complete(null);
        } else {
            var failure = new IllegalStateException("Run cleanup failed", result.cleanupFailures().getFirst().cause());
            result.cleanupFailures().stream().skip(1).forEach(item -> failure.addSuppressed(item.cause()));
            cleanup.completeExceptionally(failure);
        }
        outcome.complete(result);
    }
}
