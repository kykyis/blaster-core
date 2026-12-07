package io.blaster.http.netty.internal.transport;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;

import io.blaster.http.netty.internal.exchange.HttpExchange;

public final class CloseFailures {
    private RuntimeException failure;

    public void run(Runnable task) {
        try {
            task.run();
        } catch (CompletionException cause) {
            add(cause.getCause());
        } catch (RuntimeException | Error cause) {
            add(cause);
        }
    }

    private void add(Throwable cause) {
        if (failure == null) {
            failure = new IllegalStateException("HTTP transport cleanup failed", cause);
        } else {
            failure.addSuppressed(cause);
        }
    }

    public void await(List<CompletableFuture<Void>> operations) {
        var all = CompletableFuture.allOf(operations.toArray(CompletableFuture<?>[]::new));
        try {
            all.orTimeout(5, TimeUnit.SECONDS).join();
        } catch (CompletionException cause) {
            if (cause.getCause() instanceof TimeoutException) {
                add(cause.getCause());
            }
        }
        operations.stream().filter(CompletableFuture::isDone).forEach(operation -> run(operation::join));
    }

    public void awaitPublications(List<HttpExchange> exchanges) {
        var pending = new ArrayList<>(exchanges);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        boolean interrupted = Thread.interrupted();
        try {
            // A stage becomes readable before its synchronous subscribers return.
            // Waiting on a dependent stage could instead wait for a subscriber that calls close().
            while (true) {
                pending.removeIf(HttpExchange::isPublished);
                if (pending.isEmpty()) {
                    return;
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    add(new TimeoutException("Timed out publishing " + pending.size() + " HTTP exchange results"));
                    return;
                }
                LockSupport.parkNanos(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(1)));
                interrupted |= Thread.interrupted();
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public void throwIfAny() {
        if (failure != null) {
            throw failure;
        }
    }

    public void complete(CompletableFuture<Void> outcome) {
        if (failure == null) {
            outcome.complete(null);
        } else {
            outcome.completeExceptionally(failure);
        }
    }
}
