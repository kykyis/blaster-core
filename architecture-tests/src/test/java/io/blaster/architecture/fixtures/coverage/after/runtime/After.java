package io.blaster.architecture.fixtures.coverage.after.runtime;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import io.blaster.architecture.fixtures.coverage.after.scheduling.SchedulingHelper;

final class After {
    CompletableFuture<Void> execute(Runnable work) {
        return SchedulingHelper.execute(work);
    }

    Supplier<CompletableFuture<Void>> lambda(Runnable work) {
        return () -> CompletableFuture.runAsync(work);
    }

    static final class Nested {
        CompletableFuture<Integer> execute() {
            return CompletableFuture.supplyAsync(() -> 1);
        }
    }
}
