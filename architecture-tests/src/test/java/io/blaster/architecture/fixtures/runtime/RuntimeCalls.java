package io.blaster.architecture.fixtures.runtime;

import java.util.concurrent.CompletableFuture;

import io.blaster.architecture.fixtures.OutsideRuntime;

public final class RuntimeCalls {
    public long wallClock() {
        return System.currentTimeMillis();
    }

    public long indirectWallClock() {
        return OutsideRuntime.wallClock();
    }

    public CompletableFuture<Void> implicitRun(Runnable work) {
        return CompletableFuture.runAsync(work);
    }

    public CompletableFuture<Integer> implicitSupply() {
        return CompletableFuture.supplyAsync(() -> 1);
    }

    public CompletableFuture<Void> explicitRun(Runnable work) {
        return CompletableFuture.runAsync(work, Thread::startVirtualThread);
    }

    public CompletableFuture<Integer> explicitSupply() {
        return CompletableFuture.supplyAsync(() -> 1, Thread::startVirtualThread);
    }
}
