package io.blaster.core;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import io.blaster.api.ActionFailureException;
import io.blaster.api.UserContext;
import org.junit.jupiter.api.Test;

import static io.blaster.api.Action.action;
import static io.blaster.api.Chain.chain;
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
}
