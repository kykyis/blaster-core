package io.blaster.architecture.fixtures.coverage.after.scheduling;

import java.util.concurrent.CompletableFuture;

public final class SchedulingHelper {
    private SchedulingHelper() {
    }

    public static CompletableFuture<Void> execute(Runnable work) {
        return CompletableFuture.runAsync(work);
    }
}
