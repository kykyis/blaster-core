package io.blaster.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.api.ActionFailureException;
import io.blaster.api.FailureDraft;
import io.blaster.api.UserContext;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.IterationExecutor;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.result.ActionResult;
import org.junit.jupiter.api.Test;

import static io.blaster.api.Action.action;
import static io.blaster.api.ActionOutcome.Status.FAILED;
import static io.blaster.api.ActionOutcome.Status.SUCCESS;
import static io.blaster.api.Chain.chain;
import static io.blaster.api.Failure.Phase.BUILD_NEXT_ACTION;
import static io.blaster.api.Failure.Phase.ON_FAILURE;
import static org.junit.jupiter.api.Assertions.*;

class FailureHandlerTest {
    private final UserContext user = new UserContext(UUID.randomUUID(), "orders", 1);
    private final List<ActionResult<?>> records = new ArrayList<>();
    private final AtomicLong now = new AtomicLong();
    private String cancellation;
    private final ActionExecutor actions = new ActionExecutor(new NanoClock(now::get), () -> cancellation, records::add);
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

    @Test
    void discardsRecoveryWhenTheHandlerThrows() {
        var original = new ActionFailureException("REJECTED", "Order rejected");
        var handlerError = new IOException("Fallback failed");
        var action = action("first", context -> { throw original; }).onFailure((failure, draft) -> {
            draft.recover("fallback");
            throw handlerError;
        });

        var outcome = actions.execute(action, user);
        assertEquals(FAILED, outcome.status());
        assertFalse(outcome.hasValue());
        assertEquals("IOException", outcome.failure().reason());
        assertEquals(ON_FAILURE, outcome.failure().phase());
        assertSame(handlerError, outcome.failure().cause());
        assertSame(original, outcome.failure().originalFailure().cause());
        assertEquals(1, records.size());
        assertSame(outcome, records.getFirst().outcome());
    }

    @Test
    void skipsTheHandlerWhenCancellationIsAlreadyEffective() {
        var action = action("first", context -> {
            cancellation = "VU_DEADLINE";
            throw new ActionFailureException("REJECTED", "Order rejected");
        }).onFailure((failure, draft) -> fail("Handler must not run"));

        var outcome = actions.execute(action, user);
        assertEquals("VU_DEADLINE", outcome.failure().reason());
        assertEquals(1, records.size());
    }

    @Test
    void discardsTheDraftWhenCancelledInsideTheHandler() {
        var retainedDraft = new AtomicReference<FailureDraft<Object>>();
        var action = action("first", context -> {
            throw new ActionFailureException("REJECTED", "Order rejected");
        }).onFailure((failure, draft) -> {
            retainedDraft.set(draft);
            draft.recover("fallback");
            cancellation = "RUN_STOP";
        });

        var outcome = actions.execute(action, user);
        retainedDraft.get().recover("later");
        assertEquals("RUN_STOP", outcome.failure().reason());
        assertFalse(outcome.hasValue());
        assertEquals(1, records.size());
        assertSame(outcome, records.getFirst().outcome());
    }

    @Test
    void preservesInterruptionRaisedByTheHandler() {
        var interruption = new InterruptedException("Fallback interrupted");
        var action = action("first", context -> {
            throw new ActionFailureException("REJECTED", "Order rejected");
        }).onFailure((failure, draft) -> {
            draft.recover("fallback");
            throw interruption;
        });

        try {
            var outcome = actions.execute(action, user);
            assertEquals("INTERRUPTED", outcome.failure().reason());
            assertEquals(ON_FAILURE, outcome.failure().phase());
            assertSame(interruption, outcome.failure().cause());
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, records.size());
        } finally {
            Thread.interrupted();
        }
    }
}
