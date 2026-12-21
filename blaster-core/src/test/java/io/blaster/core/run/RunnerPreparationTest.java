package io.blaster.core.run;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RunnerPreparationTest {
    @Test
    void rollsBackPartialPreparationInReverseOrder() throws Exception {
        var order = new ArrayList<String>();
        var external = new ResourceScope();
        external.register(() -> order.add("external close"));

        var first = new ScenarioPlan("first", user -> fail("User must not start"),
                hooks("first", order), Lifecycle.none());
        var second = new ScenarioPlan("second", user -> fail("User must not start"),
                new Lifecycle<>(scope -> {
                    scope.registerResource(() -> order.add("second close"));
                    throw new IOException("Second setup failed");
                }, (scope, result) -> order.add("second teardown")), Lifecycle.none());

        var handle = new Runner()
                .start(new RunPlan(List.of(first, second), new RunSettings("first", 1), hooks("run", order)), external);
        var result = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(RunOutcome.Status.FAILED, result.status());
        assertEquals(RunOutcome.Window.NOT_STARTED, result.window());
        assertEquals("Second setup failed", result.failure().cause().getMessage());

        assertEquals(List.of("first", "second"), List.copyOf(result.scenarios().keySet()));
        assertEquals(ScopeResult.Status.COMPLETED, result.scenarios().get("first").status());
        assertEquals(ScopeResult.Status.FAILED, result.scenarios().get("second").status());
        assertSame(result.failure(), result.scenarios().get("second").failure());

        assertEquals(List.of("second close", "first teardown", "first close",
                "run teardown", "run close", "external close"), order);

        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    void validatesDuplicateScenarioIds() {
        var scenario = new ScenarioPlan("orders", user -> fail());
        assertThrows(IllegalArgumentException.class,
                () -> new RunPlan(List.of(scenario, scenario), new RunSettings("orders", 1)));
    }

    private static Lifecycle<ScopeContext, ScopeResult> hooks(String name, List<String> order) {
        return new Lifecycle<>(scope -> scope.registerResource(() -> order.add(name + " close")),
                (scope, result) -> order.add(name + " teardown"));
    }
}
