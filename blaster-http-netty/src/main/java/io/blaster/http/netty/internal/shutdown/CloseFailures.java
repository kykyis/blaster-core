package io.blaster.http.netty.internal.shutdown;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;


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

    public void add(Throwable cause) {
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
