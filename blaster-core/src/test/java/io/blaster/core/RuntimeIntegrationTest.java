package io.blaster.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.Runner;
import io.blaster.core.run.RunnerStopTest;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.core.run.result.VuResult;

import org.junit.jupiter.api.Test;

import static io.blaster.api.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class RuntimeIntegrationTest {
    @Test
    void preservesInterruptedCheckDiagnosticsAtTheUserBoundary() throws Exception {
        var interruption = new InterruptedException("Check interrupted");
        var scenario = new ScenarioPlan("orders", context -> action("read", user -> 1)
                .check("quantity", value -> { throw interruption; }));
        var result = RunnerStopTest.result(new Runner().start(new RunPlan(List.of(scenario),
                new RunSettings("orders", 1))));
        var user = result.users().get(1L);

        assertEquals(VuResult.Status.CANCELLED, user.status());
        assertEquals("quantity", user.failure().check().name());
        assertSame(interruption, user.failure().cause());
        assertEquals(1, user.iterations().getFirst().number());
    }

    @Test
    void passesEachPreparedScenarioItsOwnResultOnRollback() throws Exception {
        var earlier = new AtomicReference<ScopeResult>();
        var run = new AtomicReference<ScopeResult>();
        var cause = new IOException("Second setup failed");
        var first = new ScenarioPlan("first", user -> fail(), new Lifecycle<>(context -> {},
                (context, result) -> earlier.set(result)), Lifecycle.none());
        var second = new ScenarioPlan("second", user -> fail(), new Lifecycle<>(context -> { throw cause; },
                (context, result) -> fail()), Lifecycle.none());
        var hooks = new Lifecycle<ScopeContext, ScopeResult>(context -> {}, (context, result) -> run.set(result));
        var result = RunnerStopTest.result(new Runner().start(
                new RunPlan(List.of(first, second), new RunSettings("first", 1), hooks)));

        assertEquals(RunOutcome.Status.FAILED, result.status());
        assertTrue(earlier.get().succeeded());
        assertSame(cause, run.get().failure().cause());
    }

    @Test
    void clearsAFlagSetByTeardownBeforeClosingResources() throws Exception {
        var closed = new ArrayList<String>();
        var scenario = new ScenarioPlan("orders", context -> action("read", user -> 1), Lifecycle.none(),
                new Lifecycle<>(context -> {
                    context.registerResource(() -> {
                        assertTrue(new java.util.concurrent.CountDownLatch(0).await(1, TimeUnit.SECONDS));
                        closed.add("resource");
                    });
                }, (context, result) -> Thread.currentThread().interrupt()));
        var handle = new Runner().start(new RunPlan(List.of(scenario), new RunSettings("orders", 1)));
        assertEquals(RunOutcome.Status.COMPLETED, RunnerStopTest.result(handle).status());
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(List.of("resource"), closed);
    }
}
