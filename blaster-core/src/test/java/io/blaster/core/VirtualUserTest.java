package io.blaster.core;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.api.UserContext;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.IterationExecutor;
import io.blaster.core.internal.runtime.VirtualUser;
import io.blaster.core.internal.time.NanoClock;
import org.junit.jupiter.api.Test;

import static io.blaster.api.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class VirtualUserTest {
    @Test
    void publishesTheOutcomeBeforeConfirmingThreadExit() throws Exception {
        var user = new UserContext(UUID.randomUUID(), "orders", 1);
        var actions = new ActionExecutor(new NanoClock(() -> 0), () -> null, result -> {});
        var iterations = new IterationExecutor(actions);
        var scenarioThread = new AtomicReference<Thread>();
        var actionThread = new AtomicReference<Thread>();
        var vu = new VirtualUser<>(user, () -> iterations.execute(context -> {
            scenarioThread.set(Thread.currentThread());
            return action("record", active -> actionThread.getAndSet(Thread.currentThread()));
        }, user));
        var release = new CountDownLatch(1);
        var published = new CountDownLatch(1);
        var completion = vu.outcome().whenComplete((result, failure) -> {
            published.countDown();
            try {
                assertTrue(release.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError(exception);
            }
        });
        vu.start();
        try {
            assertTrue(published.await(5, TimeUnit.SECONDS));
            assertTrue(vu.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS).succeeded());
            assertSame(scenarioThread.get(), actionThread.get());
            assertTrue(actionThread.get().isVirtual());
            assertEquals("blaster-vu/" + user.runId() + "/1", actionThread.get().getName());
            assertFalse(vu.join(Duration.ZERO));
        } finally {
            release.countDown();
        }
        assertTrue(vu.join(Duration.ofSeconds(5)));
        completion.toCompletableFuture().get(5, TimeUnit.SECONDS);
    }
}
