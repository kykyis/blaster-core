package io.blaster.core.run;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import io.blaster.api.context.UserContext;
import io.blaster.api.state.StateScope;
import io.blaster.api.state.StateType;
import io.blaster.core.internal.time.ManualDeadlineTimer;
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
        var entered = new CountDownLatch(6);
        var release = new CountDownLatch(1);
        var scenarios = List.of("one", "two").stream()
                .map(id -> new ScenarioPlan(id, context -> action("state", user -> {
                    verifyAndSetUserState(user, longType, id);
                    entered.countDown();
                    RunFixtures.await(release);
                    return null;
                }), new Lifecycle<>(scope -> {
                    assertThrows(IllegalArgumentException.class, () -> scope.vars().scope(StateScope.USER));
                    var cell = scope.vars().scope(StateScope.SCENARIO).variable("owner", longType);
                    assertFalse(cell.get().present());
                    cell.put(id.equals("one") ? 1L : 2L);
                }, (scope, result) -> assertTrue(
                        scope.vars().scope(StateScope.SCENARIO).variable("owner", longType).get().present())),
                        Lifecycle.none()))
                .toList();
        var profile = new ClosedProfile(1, 1, Duration.ofNanos(100));
        var schedule = RunPlan.scheduled(scenarios, List.of(ScenarioSchedule.closed("one", profile),
                ScenarioSchedule.closed("two", profile)), 2);
        var lifecycle = new Lifecycle<ScopeContext, ScopeResult>(scope -> {
            assertThrows(IllegalArgumentException.class, () -> scope.vars().scope(StateScope.SCENARIO));
            var worker = scope.vars().instance().variable("same", longType);
            assertFalse(worker.get().present());
            worker.put(11L);
            scope.vars().global().variable("same", longType).put(21L);
            scope.vars().scope(StateScope.TEST).variable("same", longType).put(31L);
        }, (scope, result) -> {
        });

        var plan = new RunPlan(schedule.scenarios(), schedule.settings(), lifecycle, null, null, null, null,
                schedule.schedules());
        var clocks = IntStream.range(0, 3).mapToObj(index -> new ManualDeadlineTimer()).toList();
        var runs = clocks.stream().map(clock -> new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock)
                .start(plan)).toList();

        try {
            RunFixtures.await(entered);
            for (var clock : clocks) {
                clock.advance(100);
                while (clock.runNextReady()) {
                    // End admission after all scenarios have observed their own state.
                }
            }
        } finally {
            release.countDown();
        }

        for (var run : runs) {
            var outcome = run.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(RunOutcome.Status.COMPLETED, outcome.status());
            assertNull(outcome.failure());
            assertEquals(0, outcome.actionCounts().failed());
            run.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    private static void verifyAndSetUserState(UserContext user, StateType<Long> longType, String id) {
        assertEquals(11L, user.vars().instance().variable("same", longType).get().value());
        assertEquals(21L, user.vars().global().variable("same", longType).get().value());
        assertEquals(31L, user.vars().scope(StateScope.TEST).variable("same", longType).get().value());
        assertEquals(id.equals("one") ? 1L : 2L,
                user.vars().scope(StateScope.SCENARIO).variable("owner", longType).get().value());

        user.vars().scope(StateScope.USER).counter("seen").increment(1);
        user.vars().local().put("mutable", StringBuilder.class, new StringBuilder("local"));
    }
}
