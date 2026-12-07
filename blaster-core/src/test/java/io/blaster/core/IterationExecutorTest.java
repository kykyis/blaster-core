package io.blaster.core;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import io.blaster.api.Action;
import io.blaster.api.Scenario;
import io.blaster.api.UserContext;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.IterationExecutor;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.result.ActionResult;
import org.junit.jupiter.api.Test;

import static io.blaster.api.Action.action;
import static io.blaster.api.Failure.Phase.BUILD_ITERATION;
import static org.junit.jupiter.api.Assertions.*;

class IterationExecutorTest {
    private final UserContext user = new UserContext(UUID.randomUUID(), "orders", 1);
    private final List<ActionResult<?>> results = new ArrayList<>();
    private final IterationExecutor executor = new IterationExecutor(
            new ActionExecutor(new NanoClock(() -> 0), () -> null, results::add));

    @Test
    void scenarioCanReturnADeferredActionAndUsesItsOwnRunContext() throws Exception {
        Action<UserContext> action = action("capture", context -> context);
        Scenario scenario = context -> action;
        assertSame(action, scenario.iteration(user));
        assertTrue(results.isEmpty());

        var nextRun = new UserContext(UUID.randomUUID(), user.scenarioId(), user.vuId());
        assertTrue(executor.execute(scenario, user).succeeded());
        assertTrue(executor.execute(scenario, nextRun).succeeded());
        assertSame(user, results.getFirst().outcome().value());
        assertSame(nextRun, results.getLast().outcome().value());
        assertNotEquals(user, nextRun);
    }

    @Test
    void recordsNullIterationAsBuildFailure() {
        var result = executor.execute(context -> null, user);
        assertEquals("INVALID_ITERATION", result.failure().reason());
        assertEquals(BUILD_ITERATION, result.failure().phase());
        assertTrue(results.isEmpty());
    }
}
