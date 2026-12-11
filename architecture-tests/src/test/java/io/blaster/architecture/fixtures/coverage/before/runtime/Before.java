package io.blaster.architecture.fixtures.coverage.before.runtime;

import java.util.concurrent.CompletableFuture;

final class Before {
    CompletableFuture<Void> execute(Runnable work) {
        return CompletableFuture.runAsync(work);
    }
}
