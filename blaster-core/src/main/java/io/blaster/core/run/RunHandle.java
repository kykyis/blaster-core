package io.blaster.core.run;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

import io.blaster.api.failure.Failure;
import io.blaster.core.internal.lifecycle.RejectedSubmission;
import io.blaster.core.run.plan.ClosedRevision;
import io.blaster.core.run.result.RevisionDecision;
import io.blaster.core.run.result.RunOutcome;

public final class RunHandle {
    private final CompletableFuture<RunOutcome> outcome = new CompletableFuture<>();
    private final CompletionStage<RunOutcome> publicOutcome = outcome.minimalCompletionStage();
    private final CompletableFuture<Void> cleanup = new CompletableFuture<>();
    private final CompletionStage<Void> publicCleanup = cleanup.minimalCompletionStage();

    private final CompletableFuture<Throwable> reserve;
    private final UUID runId;
    private final Runnable requestStop;
    private final Function<ClosedRevision, RevisionDecision> revisions;

    RunHandle(UUID runId, Runnable requestStop) {
        this(runId, requestStop, command -> new RevisionDecision(RevisionDecision.Status.NOT_RUNNING, 0));
    }

    RunHandle(UUID runId, Runnable requestStop, Function<ClosedRevision, RevisionDecision> revisions) {
        this.runId = runId;
        this.requestStop = requestStop;
        this.revisions = revisions;
        reserve = reservePublisher(outcome);
    }

    // Before handoff, guarantee a second publisher even if no more threads can start at rollback.
    private static CompletableFuture<Throwable> reservePublisher(CompletableFuture<RunOutcome> outcome) {
        var request = new CompletableFuture<Throwable>();
        Thread.ofVirtual().inheritInheritableThreadLocals(false).name("blaster-outcome-reserve").start(() -> {
            var failure = request.join();
            if (failure != null) {
                outcome.completeExceptionally(failure);
            }
        });
        return request;
    }

    public RevisionDecision reviseClosed(ClosedRevision command) {
        return revisions.apply(Objects.requireNonNull(command, "command"));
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
        try {
            RejectedSubmission.withFallback(Thread::startVirtualThread)
                    .execute(() -> outcome.completeExceptionally(failure));
            reserve.complete(null);
        } catch (RuntimeException | Error launchFailure) {
            if (launchFailure != cause) {
                cause.addSuppressed(launchFailure);
            }
            reserve.complete(failure);
        }
        cleanup.completeExceptionally(failure);
    }

    void finishCleanup(List<Failure> failures) {
        reserve.complete(null);
        if (failures.isEmpty()) {
            cleanup.complete(null);
        } else {
            var failure = new IllegalStateException("Run cleanup failed", failures.getFirst().cause());
            failures.stream().skip(1).forEach(item -> failure.addSuppressed(item.cause()));
            cleanup.completeExceptionally(failure);
        }
    }
}
