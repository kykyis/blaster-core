package io.blaster.core.internal.runtime;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import io.blaster.api.Scenario;
import io.blaster.api.context.UserContext;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.IterationExecutor;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.result.ActionResult;
import io.blaster.core.run.result.IterationResult;
import io.blaster.core.run.result.VuResult;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static io.blaster.api.action.Chain.chain;
import static io.blaster.api.failure.Failure.Phase.BUILD_ITERATION;
import static io.blaster.api.failure.Failure.Phase.BUILD_NEXT_ACTION;
import static org.junit.jupiter.api.Assertions.*;

class VuWorkTest {
    private final UserContext user = new UserContext(UUID.randomUUID(), "orders", 1);
    private final List<ActionResult<?>> results = new ArrayList<>();
    private final IterationExecutor iterations = new IterationExecutor(
            new ActionExecutor(new NanoClock(() -> 0), () -> null, results::add));

    @Test
    void distinguishesIterationFailureFromVuFailure() {
        var result = run(context -> action("fail", active -> {
            throw new IOException();
        }));
        assertEquals(VuResult.Status.COMPLETED, result.status());
        assertEquals(IterationResult.Status.FAILED, result.iterations().getFirst().status());

        result = run(context -> {
            throw new AssertionError();
        });
        assertEquals(VuResult.Status.FAILED, result.status());
        assertEquals(BUILD_ITERATION, result.failure().phase());

        result = run(context -> null);
        assertEquals("INVALID_ITERATION", result.failure().reason());
    }

    @Test
    void rejectsFailedFactoriesAtTheVuBoundary() {
        var result = run(context -> chain(action("first", active -> 1))
                .thenWithResult(value -> {
                    throw new IOException();
                }));
        assertEquals(VuResult.Status.FAILED, result.status());
        assertEquals(BUILD_NEXT_ACTION, result.failure().phase());
        assertEquals(1, results.size());
    }

    @Test
    void classifiesInterruptedWorkAsCancelled() {
        try {
            var result = run(context -> action("interrupt", active -> {
                throw new InterruptedException();
            }));
            assertEquals(VuResult.Status.CANCELLED, result.status());
            assertEquals(IterationResult.Status.CANCELLED, result.iterations().getFirst().status());
            assertEquals("INTERRUPTED", result.failure().reason());
        } finally {
            Thread.interrupted();
        }
    }

    private VuResult run(Scenario scenario) {
        return new VuWork(iterations, scenario, user).run();
    }
}
