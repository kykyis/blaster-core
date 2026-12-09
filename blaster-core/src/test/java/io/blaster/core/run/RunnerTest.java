package io.blaster.core.run;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.core.run.result.VuResult;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class RunnerTest {
    @Test
    void runsFourUsersWithUniqueIdsAndOneScenarioSetup() throws Exception {
        var setup = new AtomicInteger();
        var ids = ConcurrentHashMap.<Long>newKeySet();
        var barrier = new CyclicBarrier(4);
        var scenario = new ScenarioPlan("orders", context -> action("wait", user -> {
            ids.add(user.vuId());
            barrier.await(5, TimeUnit.SECONDS);
            return null;
        }), new Lifecycle<>(scope -> setup.incrementAndGet(), (scope, result) -> {
        }), Lifecycle.none());
        var handle = new Runner().start(new RunPlan(List.of(scenario), new RunSettings("orders", 4)));
        var result = handle.outcome().toCompletableFuture().get(8, TimeUnit.SECONDS);

        assertEquals(RunOutcome.Status.COMPLETED, result.status());
        assertEquals(RunOutcome.Window.COMPLETE, result.window());
        assertEquals(1, setup.get());
        assertEquals(Set.of(1L, 2L, 3L, 4L), ids);
        assertEquals(ids, result.users().keySet());
        assertTrue(result.users().values().stream().allMatch(user -> user.iterations().getFirst().succeeded()));
    }

    @Test
    void keepsRunningOtherUsersWhenOneUserFailsDuringScenarioConstruction() throws Exception {
        var scenario = new ScenarioPlan("orders", context -> {
            if (context.vuId() == 1) {
                throw new IOException("Build failed");
            }
            return action("record", user -> true);
        });
        var plan = new RunPlan(List.of(scenario), new RunSettings("orders", 2));
        var result = new Runner().start(plan).outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(RunOutcome.Status.FAILED, result.status());
        assertEquals("Build failed", result.failure().cause().getMessage());
        assertEquals(VuResult.Status.FAILED, result.users().get(1L).status());
        assertTrue(result.users().get(2L).iterations().getFirst().succeeded());
        assertThrows(IllegalArgumentException.class,
                () -> new RunSettings("orders", 3, 2, IterationPolicy.ONCE));
    }
}
