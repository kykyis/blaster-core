package io.blaster.core.run;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.core.run.result.VuResult;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class RunnerExitQueueTest {
    @Test
    void confirmsAFastUserNearTheEndOfALargeGroupBeforeSlowUsersExit() throws Exception {
        int users = 400;
        long fastId = 390;
        var ready = new CountDownLatch(users);
        var releaseFast = new CountDownLatch(1);
        var releaseSlow = new CountDownLatch(1);
        var fast = new AtomicReference<Thread>();
        var scenario = new ScenarioPlan("group", context -> action("wait", user -> {
            if (user.vuId() == fastId) {
                fast.set(Thread.currentThread());
                ready.countDown();
                assertTrue(releaseFast.await(5, TimeUnit.SECONDS));
                return null;
            }
            ready.countDown();
            awaitSlowRelease(releaseSlow);
            return null;
        }));

        var settings = new RunSettings("group", users, users, IterationPolicy.ONCE, null,
                Duration.ofSeconds(1), Duration.ZERO);
        var handle = new Runner().start(new RunPlan(List.of(scenario), settings));

        try {
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            releaseFast.countDown();
            assertTrue(fast.get().join(Duration.ofSeconds(5)));
            handle.stop();

            var partial = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(RunOutcome.Status.STOP_INCOMPLETE, partial.status());
            assertEquals(VuResult.Status.COMPLETED, partial.users().get(fastId).status());
            assertEquals(users - 1, partial.pendingUsers().size());
            assertFalse(partial.pendingUsers().contains(fastId));
        } finally {
            releaseFast.countDown();
            releaseSlow.countDown();
        }
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static void awaitSlowRelease(CountDownLatch releaseSlow) {
        while (true) {
            try {
                assertTrue(releaseSlow.await(5, TimeUnit.SECONDS));
                return;
            } catch (InterruptedException ignored) {
                // Hold the user until the partial result is published.
            }
        }
    }
}
