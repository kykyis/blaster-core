package io.blaster.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.api.UserContext;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.IterationExecutor;
import io.blaster.core.internal.runtime.VirtualUser;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.run.result.IterationResult;
import io.blaster.core.run.result.VuResult;
import org.junit.jupiter.api.Test;

import static io.blaster.api.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class VuLifecycleTest {
    private final UserContext identity = new UserContext(UUID.randomUUID(), "orders", 1);
    private final IterationExecutor executor = new IterationExecutor(
            new ActionExecutor(new NanoClock(() -> 0), () -> null, result -> {}));

    @Test
    void runsHooksOnTheSameThreadAndClearsVariablesAfterTeardown() throws Exception {
        var order = new ArrayList<String>();
        var context = new AtomicReference<UserContext>();
        var owner = new AtomicReference<Thread>();
        var hooks = new Lifecycle<UserContext, VuResult>(user -> {
            context.set(user);
            owner.set(Thread.currentThread());
            user.vars().local().put("key", String.class, "value");
            user.registerResource(() -> order.add("close"));
            order.add("setup");
        }, (user, result) -> {
            assertSame(context.get(), user);
            assertSame(owner.get(), Thread.currentThread());
            assertEquals(IterationResult.Status.FAILED, result.iterations().getFirst().status());
            assertEquals("value", user.vars().local().get("key", String.class).value());
            order.add("teardown");
        });
        var work = new VuWork(executor, user -> action("fail", active -> {
            assertSame(owner.get(), Thread.currentThread());
            assertSame(context.get(), active);
            throw new IOException("Action failed");
        }), identity, hooks);

        assertEquals(VuResult.Status.COMPLETED, start(work).status());
        assertTrue(owner.get().isVirtual());
        assertEquals(List.of("setup", "teardown", "close"), order);
        assertFalse(context.get().vars().local().get("key", String.class).present());
    }

    @Test
    void cleansPartiallyPreparedResourcesWithoutEnteringTeardown() throws Exception {
        var order = new ArrayList<String>();
        var hooks = new Lifecycle<UserContext, VuResult>(user -> {
            user.registerResource(() -> order.add("close"));
            throw new IOException("Setup failed");
        }, (user, result) -> order.add("teardown"));
        var result = start(new VuWork(executor, user -> fail("Scenario must not run"), identity, hooks));
        assertEquals(VuResult.Status.FAILED, result.status());
        assertTrue(result.iterations().isEmpty());
        assertEquals(List.of("close"), order);
    }

    private VuResult start(VuWork work) throws Exception {
        var vu = new VirtualUser<>(identity, work::run);
        vu.start();
        return vu.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }
}
