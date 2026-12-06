package io.blaster.core;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ThreadFactory;
import java.util.function.Supplier;

import io.blaster.api.UserContext;

final class VirtualUser<T> {
    private final CompletableFuture<T> outcome = new CompletableFuture<>();
    private final CompletionStage<T> readOnlyOutcome = outcome.minimalCompletionStage();
    private final Thread thread;

    VirtualUser(UserContext user, Supplier<T> work) {
        this(Thread.ofVirtual().name("blaster-vu/" + user.runId() + "/" + user.vuId()).factory(), work);
    }

    VirtualUser(ThreadFactory threads, Supplier<T> work) {
        thread = threads.newThread(() -> {
            try {
                outcome.complete(work.get());
            } catch (RuntimeException | Error failure) {
                outcome.completeExceptionally(failure);
            }
        });
    }

    Thread thread() {
        return thread;
    }

    void start() {
        thread.start();
    }

    CompletionStage<T> outcome() {
        return readOnlyOutcome;
    }

    boolean join(Duration timeout) throws InterruptedException {
        return thread.join(timeout);
    }
}
