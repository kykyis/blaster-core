package io.blaster.core.run;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.blaster.api.failure.Failure;
import io.blaster.core.run.result.RunOutcome;

public final class RunHandle {
    private final CompletableFuture<RunOutcome> outcome = new CompletableFuture<>();
    private final CompletionStage<RunOutcome> publicOutcome = outcome.minimalCompletionStage();
    private final CompletableFuture<Void> cleanup = new CompletableFuture<>();
    private final CompletionStage<Void> publicCleanup = cleanup.minimalCompletionStage();

    private final UUID runId;
    private final Runnable requestStop;

    RunHandle(UUID runId, Runnable requestStop) {
        this.runId = runId;
        this.requestStop = requestStop;
    }

    public UUID runId() {
        return runId;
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

    void publish(RunOutcome result) {
        outcome.complete(result);
    }

    void failFinalization(Throwable cause) {
        var failure = new IllegalStateException("Run finalization failed", cause);
        // Keep cleanup waiters independent of synchronous observers of the outcome.
        Thread.startVirtualThread(() -> outcome.completeExceptionally(failure));
        cleanup.completeExceptionally(failure);
    }

    void finishCleanup(List<Failure> failures) {
        if (failures.isEmpty()) {
            cleanup.complete(null);
        } else {
            var failure = new IllegalStateException("Run cleanup failed", failures.getFirst().cause());
            failures.stream().skip(1).forEach(item -> failure.addSuppressed(item.cause()));
            cleanup.completeExceptionally(failure);
        }
    }
}
