package io.blaster.core;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import io.blaster.api.ActionFailureException;
import io.blaster.api.UserContext;
import org.junit.jupiter.api.Test;

import static io.blaster.api.Action.action;
import static io.blaster.api.ActionOutcome.Status.SUCCESS;
import static io.blaster.api.Chain.chain;
import static io.blaster.api.Failure.Phase.BUILD_NEXT_ACTION;
import static org.junit.jupiter.api.Assertions.*;

class FailureHandlerTest {
    private final UserContext user = new UserContext(UUID.randomUUID(), "orders", 1);
    private final List<ActionResult<?>> records = new ArrayList<>();
    private final AtomicLong now = new AtomicLong();
    private final ActionExecutor actions = new ActionExecutor(new NanoClock(now::get), () -> null, records::add);
    private final IterationExecutor iterations = new IterationExecutor(actions);

    @Test
    void publishesRecoveryOnceAndPassesPresentNullWithoutChargingHandlerTime() {
        var calls = new AtomicInteger();
        var original = new ActionFailureException("REJECTED", "Order rejected");
        var first = action("first", context -> {
            now.addAndGet(8);
            throw original;
        }).onFailure((failure, draft) -> {
            assertSame(original, failure.cause());
            assertSame(failure, draft.outcome().failure());
            assertEquals(1, calls.incrementAndGet());
            draft.recover(null);
            now.addAndGet(100);
        });
        var iteration = chain(first).thenWithResult(value -> {
            assertNull(value);
            return action("second", context -> "seen");
        });

        assertTrue(iterations.execute(context -> iteration, user).succeeded());
        assertEquals(2, records.size());
        assertEquals(1, calls.get());
        assertEquals(8, records.getFirst().durationNanos());
        assertEquals(SUCCESS, records.getFirst().outcome().status());
        assertTrue(records.getFirst().outcome().hasValue());
        assertNull(records.getFirst().outcome().failure());
        assertEquals("seen", records.getLast().outcome().value());
    }

    @Test
    void recoveryWithoutAValuePreventsTheDependentActionFromStarting() {
        var first = action("first", context -> {
            throw new ActionFailureException("REJECTED", "Order rejected");
        }).onFailure((failure, draft) -> draft.recover());
        var iteration = chain(first).thenWithResult(value -> fail("Factory must not run"));

        var result = iterations.execute(context -> iteration, user);
        assertEquals("REQUIRED_INPUT_MISSING", result.failure().reason());
        assertEquals(BUILD_NEXT_ACTION, result.failure().phase());
        assertEquals(1, records.size());
        assertEquals(SUCCESS, records.getFirst().outcome().status());
        assertFalse(records.getFirst().outcome().hasValue());
    }
}
