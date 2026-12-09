package io.blaster.core.run;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.blaster.core.run.result.RunOutcome;

import static org.junit.jupiter.api.Assertions.assertTrue;

public final class RunFixtures {
    private RunFixtures() {
    }

    public static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }

    public static RunOutcome result(RunHandle handle) throws Exception {
        return handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }
}
