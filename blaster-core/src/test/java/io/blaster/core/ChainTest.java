package io.blaster.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.ActionFailureException;
import io.blaster.api.UserContext;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.IterationExecutor;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.result.ActionResult;
import org.junit.jupiter.api.Test;

import static io.blaster.api.Action.action;
import static io.blaster.api.Chain.chain;
import static io.blaster.api.Failure.Phase.BUILD_NEXT_ACTION;
import static org.junit.jupiter.api.Assertions.*;

class ChainTest {
    private final UserContext user = new UserContext(UUID.randomUUID(), "orders", 1);
    private final List<ActionResult<?>> results = new ArrayList<>();
    private final IterationExecutor executor = new IterationExecutor(
            new ActionExecutor(new NanoClock(() -> 0), () -> null, results::add));

    @Test
    void runsActionsInOrderOnTheCallingThread() {
        var calls = new ArrayList<String>();
        var caller = Thread.currentThread();
        var first = action("first", context -> {
            assertSame(caller, Thread.currentThread());
            return calls.add("first");
        });
        var second = action("second", context -> calls.add("second"));

        assertThrows(NullPointerException.class, () -> chain(null));
        assertTrue(executor.execute(context -> chain(first).then(second), user).succeeded());
        assertEquals(List.of("first", "second"), calls);
        assertEquals(calls, results.stream().map(ActionResult::name).toList());
    }

    @Test
    void stopsOnTheFirstFailureAndKeepsItsCause() {
        var cause = new ActionFailureException("REJECTED", "Order rejected");
        var first = action("first", context -> { throw cause; });
        var second = action("second", context -> fail("Second action must not run"));

        var outcome = executor.execute(context -> chain(first).then(second), user);
        assertEquals(1, results.size());
        assertSame(results.getFirst().outcome().failure(), outcome.failure());
        assertSame(cause, outcome.failure().cause());
    }

    @Test
    void bindsValuesToEachOccurrenceAndEachIteration() {
        var counter = new AtomicInteger();
        var read = action("read", context -> counter.incrementAndGet());
        var values = new ArrayList<Integer>();
        var chain = chain(read)
                .thenWithResult(value -> action("record", context -> values.add(value)))
                .then(read)
                .thenWithResult(value -> action("record", context -> values.add(value)));

        assertTrue(executor.execute(context -> chain, user).succeeded());
        var anotherUser = new UserContext(user.runId(), user.scenarioId(), 2);
        assertTrue(executor.execute(context -> chain, anotherUser).succeeded());
        assertEquals(List.of(1, 2, 3, 4), values);
        assertEquals(8, results.size());
    }

    @Test
    void passesPresentNullToTheDependentFactory() {
        var chain = chain(action("empty", context -> null))
                .thenWithResult(value -> {
                    assertNull(value);
                    return action("record", context -> "seen");
                });

        assertTrue(executor.execute(context -> chain, user).succeeded());
        assertEquals("seen", results.getLast().outcome().value());
    }

    @Test
    void attributesFactoryExceptionsToTheIterationWithoutRecordingANextAction() {
        var cause = new IOException("factory failed");
        var chain = chain(action("first", context -> 42)).thenWithResult(value -> { throw cause; });

        var result = executor.execute(context -> chain, user);
        assertEquals(BUILD_NEXT_ACTION, result.failure().phase());
        assertSame(cause, result.failure().cause());
        assertEquals(1, results.size());
    }
}
