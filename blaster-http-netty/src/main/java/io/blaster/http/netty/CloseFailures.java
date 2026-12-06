package io.blaster.http.netty;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

final class CloseFailures {
    private RuntimeException failure;

    void run(Runnable task) {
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

    void await(List<CompletableFuture<Void>> operations) {
        var all = CompletableFuture.allOf(operations.toArray(CompletableFuture<?>[]::new));
        try {
            all.orTimeout(5, TimeUnit.SECONDS).join();
        } catch (CompletionException cause) {
            if (cause.getCause() instanceof java.util.concurrent.TimeoutException) {
                add(cause.getCause());
            }
        }
        operations.stream().filter(CompletableFuture::isDone).forEach(operation -> run(operation::join));
    }

    void complete(CompletableFuture<Void> outcome) {
        if (failure == null) {
            outcome.complete(null);
        } else {
            outcome.completeExceptionally(failure);
        }
    }
}
