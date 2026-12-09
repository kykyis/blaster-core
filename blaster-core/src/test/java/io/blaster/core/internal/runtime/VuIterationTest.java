package io.blaster.core.internal.runtime;

import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import io.blaster.api.context.UserContext;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.IterationExecutor;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.result.IterationResult;
import io.blaster.core.run.result.VuResult;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static io.blaster.api.action.Chain.chain;
import static org.junit.jupiter.api.Assertions.*;

class VuIterationTest {
    private final UserContext user = new UserContext(UUID.randomUUID(), "orders", 1);
    private final AtomicLong now = new AtomicLong();
    private final NanoClock clock = new NanoClock(now::get);
    private final IterationExecutor iterations = new IterationExecutor(
            new ActionExecutor(clock, () -> null, result -> {
            }));

    @Test
    void countsFailedIterationsAndKeepsUserStateOnTheSameThread() {
        var caller = Thread.currentThread();
        var attempt = new AtomicInteger();
        var work = new VuWork(iterations, context -> {
            int number = attempt.incrementAndGet();
            var write = action("write", active -> {
                assertSame(caller, Thread.currentThread());
                if (number == 1) {
                    active.vars().local().put("order", String.class, "first");
                } else {
                    assertEquals("first", active.vars().local().get("order", String.class).value());
                }
                return number;
            });
            return chain(write).thenWithResult(value -> action("verify", active -> {
                assertEquals(number, value);
                if (number == 1) {
                    throw new IOException("First iteration failed");
                }
                now.set(10);
                return null;
            }));
        }, user, Lifecycle.none(), new IterationPolicy(2, Duration.ofNanos(10)), clock, 0);

        var result = work.run();
        assertEquals(VuResult.Status.COMPLETED, result.status());
        assertEquals(2, result.iterations().size());
        assertEquals(IterationResult.Status.FAILED, result.iterations().getFirst().status());
        assertTrue(result.iterations().getLast().succeeded());
    }

    @Test
    void excludesTheWindowEndAndAllowsZeroIterations() {
        var calls = new AtomicInteger();
        var hooks = new Lifecycle<UserContext, VuResult>(user -> calls.incrementAndGet(),
                (user, result) -> calls.incrementAndGet());
        assertThrows(IllegalArgumentException.class, () -> new IterationPolicy(-1, null));
        for (var policy : new IterationPolicy[]{
                new IterationPolicy(1, Duration.ZERO), new IterationPolicy(0, null)
        }) {
            var work = new VuWork(iterations, context -> fail(), user, hooks, policy, clock, 0);
            assertTrue(work.run().iterations().isEmpty());
        }
        assertEquals(4, calls.get());
    }
}
