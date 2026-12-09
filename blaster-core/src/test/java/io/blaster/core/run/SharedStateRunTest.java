package io.blaster.core.run;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.state.StateScope;
import io.blaster.api.state.StateType;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.RunOutcome;
import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class SharedStateRunTest {
    @Test
    void scopesShareOnlyWithinTheirOwnersAcrossConcurrentRuns() throws Exception {
        var longType = StateType.of(Long.class);
        var seen = new AtomicInteger();
        var scenarios = List.of("one", "two").stream().map(id -> new ScenarioPlan(id, context -> action("state", user -> {
            assertEquals(11L, user.vars().instance().variable("same", longType).get().value());
            assertEquals(21L, user.vars().global().variable("same", longType).get().value());
            assertEquals(31L, user.vars().scope(StateScope.TEST).variable("same", longType).get().value());
            assertEquals(id.equals("one") ? 1L : 2L,
                    user.vars().scope(StateScope.SCENARIO).variable("owner", longType).get().value());
            user.vars().scope(StateScope.USER).counter("seen").increment(1);
            user.vars().local().put("mutable", StringBuilder.class, new StringBuilder("local"));
            seen.incrementAndGet();
            return null;
        }), new Lifecycle<>(scope -> {
            assertThrows(IllegalArgumentException.class, () -> scope.vars().scope(StateScope.USER));
            var cell = scope.vars().scope(StateScope.SCENARIO).variable("owner", longType);
            assertFalse(cell.get().present());
            cell.put(id.equals("one") ? 1L : 2L);
        }, (scope, result) -> assertTrue(scope.vars().scope(StateScope.SCENARIO).variable("owner", longType).get().present())), Lifecycle.none())).toList();
        var profile = new ClosedProfile(1, 1, Duration.ofMillis(200));
        var schedule = RunPlan.scheduled(scenarios, List.of(ScenarioSchedule.closed("one", profile),
                ScenarioSchedule.closed("two", profile)), 2);
        var lifecycle = new Lifecycle<ScopeContext, ScopeResult>(scope -> {
            assertThrows(IllegalArgumentException.class, () -> scope.vars().scope(StateScope.SCENARIO));
            var worker = scope.vars().instance().variable("same", longType);
            assertFalse(worker.get().present());
            worker.put(11L);
            scope.vars().global().variable("same", longType).put(21L);
            scope.vars().scope(StateScope.TEST).variable("same", longType).put(31L);
        }, (scope, result) -> {});
        var plan = new RunPlan(schedule.scenarios(), schedule.settings(), lifecycle, null, null, null, null,
                schedule.schedules());
        var runner = new Runner();
        var first = runner.start(plan);
        var second = runner.start(plan);
        for (var run : List.of(first, second, runner.start(plan))) {
            var outcome = run.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(RunOutcome.Status.COMPLETED, outcome.status());
            assertNull(outcome.failure());
            assertEquals(0, outcome.actionCounts().failed());
            run.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
        assertTrue(seen.get() >= 6);
    }
}
