package io.blaster.cli;

import java.io.PrintStream;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import io.blaster.core.run.RunHandle;
import io.blaster.core.run.result.ConsoleReport;
import io.blaster.core.run.result.OperationCounts;
import io.blaster.core.run.result.RunOutcome;

final class RunShutdown {
    private final CompletableFuture<RunHandle> handoff = new CompletableFuture<>();
    private final CompletableFuture<Void> reportDone = new CompletableFuture<>();
    private final AtomicBoolean reported = new AtomicBoolean();
    private final PrintStream out;
    private final PrintStream err;

    private RunHandle active;
    private boolean stopRequested;

    RunShutdown(PrintStream out, PrintStream err) {
        this.out = out;
        this.err = err;
    }

    synchronized void publish(RunHandle handle) {
        active = handle;
        if (stopRequested) {
            handle.stop();
        }
        handoff.complete(handle);
    }

    synchronized void requestStop() {
        if (!stopRequested) {
            stopRequested = true;
            if (active != null) {
                active.stop();
            }
        }
    }

    void startFailed(Throwable failure) {
        handoff.completeExceptionally(failure);
    }

    void report(RunOutcome outcome) {
        if (reported.compareAndSet(false, true)) {
            try {
                out.print(ConsoleReport.format(outcome));
                if (outcome.failure() != null) {
                    err.println("Run failure: " + OperationCounts.reasonCode(outcome.failure().reason()) + " ("
                            + outcome.failure().phase() + ")");
                }
                out.flush();
                err.flush();
            } finally {
                reportDone.complete(null);
            }
        }
    }

    void shutdown(Duration budget) {
        shutdown(budget, null);
    }

    void shutdown(Duration budget, CompletableFuture<Void> stateClosed) {
        long deadline = System.nanoTime() + budget.toNanos();
        String phase = "startup before the run handle was published";
        try {
            requestStop();
            var handle = await(handoff, deadline);

            phase = "waiting for the run outcome";
            await(handle.outcome().toCompletableFuture(), deadline);

            phase = "waiting for the run report";
            await(reportDone, deadline);

            phase = "waiting for resource cleanup";
            await(handle.cleanup().toCompletableFuture(), deadline);

            if (stateClosed != null) {
                phase = "waiting for the run state to close";
                await(stateClosed, deadline);
            }
        } catch (TimeoutException expired) {
            err.println("Shutdown budget exhausted during " + phase);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException failure) {
            err.println("Shutdown failed during " + phase + ": " + failure.getCause());
        }
    }

    private static <T> T await(CompletableFuture<T> future, long deadline)
            throws InterruptedException, ExecutionException, TimeoutException {
        return future.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
    }
}
