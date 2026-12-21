package io.blaster.core.run;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class ResourceHandoffTest {
    @Test
    void transfersExternalResourcesOnceAndRejectsLateRegistrations() throws Exception {
        var scope = new ResourceScope();
        var closed = new AtomicInteger();
        var setup = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        scope.register(closed::incrementAndGet);

        var plan = new RunPlan(List.of(new ScenarioPlan("scope", user -> action("pass", context -> true))),
                new RunSettings("scope", 1), new Lifecycle<>(context -> {
                    setup.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                }, (context, result) -> assertEquals(0, closed.get())));
        var runner = new Runner();
        var handle = runner.start(plan, scope);

        try {
            assertTrue(setup.await(5, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, () -> scope.register(() -> fail()));
            assertThrows(IllegalStateException.class, () -> runner.start(plan, scope));
            assertEquals(0, closed.get());
        } finally {
            release.countDown();
        }

        assertEquals(RunOutcome.Status.COMPLETED, RunFixtures.result(handle).status());
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(1, closed.get());
    }

    @Test
    void releasesTransferredResourcesWhenCoordinatorCreationFails() {
        var scope = new ResourceScope();
        var closed = new AtomicInteger();
        scope.register(closed::incrementAndGet);
        var failStart = new IllegalStateException("Coordinator unavailable");
        var runner = new Runner(NanoClock.system(), task -> {
            throw failStart;
        });
        var plan = new RunPlan(List.of(new ScenarioPlan("scope", user -> fail())), new RunSettings("scope", 1));

        assertSame(failStart, assertThrows(IllegalStateException.class, () -> runner.start(plan, scope)));
        assertEquals(1, closed.get());
        assertThrows(IllegalStateException.class, () -> scope.register(() -> fail()));
    }
}
