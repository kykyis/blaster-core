package io.blaster.core.run;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.run.plan.HistorySettings;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.core.run.result.VuResult;
import io.blaster.api.context.UserContext;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScheduledRun;
import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class ClosedScheduleTest {
    @Test
    void rejectsACapBelowTheTargetBeforeTheScenarioCanPrepare() {
        var scenario = new ScenarioPlan("work", user -> fail("Scenario must not run"));
        assertThrows(IllegalArgumentException.class, () -> new ScheduledRun(scenario, 2, 1, Duration.ofSeconds(1)));
    }

    @Test
    void drainsTheIterationThatWasAdmittedBeforeTheEndOfTheWindow() throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var iterations = new AtomicInteger();
            var scenario = new ScenarioPlan("work", user -> action("work", context -> {
                iterations.incrementAndGet();
                clock.advance(10);
                return true;
            }));
            var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
            var outcome = RunFixtures.result(runner.start(new ScheduledRun(scenario, 1, 1, Duration.ofNanos(25)).plan()));
            assertEquals(3, iterations.get());
            assertEquals(3, outcome.iterationCounts().succeeded());
            assertEquals(1, outcome.vuHistory().exits().total());
        }
    }

    @Test
    void replacesNormalExitsOnlyAfterTheirTeardown() throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var active = new AtomicInteger();
            var setups = new AtomicInteger();
            var hooks = new Lifecycle<UserContext, VuResult>(user -> {
                assertEquals(1, active.incrementAndGet());
                setups.incrementAndGet();
            }, (user, result) -> assertEquals(0, active.decrementAndGet()));
            var scenario = new ScenarioPlan("work", user -> action("work", context -> {
                clock.advance(10);
                return true;
            }), Lifecycle.none(), hooks);
            var fixedWindow = new RunSettings("work", 1, 1, new IterationPolicy(1, Duration.ofNanos(25)), null,
                    Duration.ZERO, Duration.ZERO, HistorySettings.DEFAULT, true);
            var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
            var result = RunFixtures.result(runner.start(new RunPlan(List.of(scenario), fixedWindow)));
            assertEquals(3, setups.get());
            assertEquals(3, result.vuHistory().exits().succeeded());
            assertEquals(0, active.get());
        }
    }

    @Test
    void doesNotReplaceTerminalSetupFailures() throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var setups = new AtomicInteger();
            var hooks = new Lifecycle<UserContext, VuResult>(user -> {
                setups.incrementAndGet();
                throw new IllegalStateException("Setup failed");
            }, (user, result) -> fail("Teardown requires completed setup"));
            var scenario = new ScenarioPlan("work", user -> fail("Setup must fail"), Lifecycle.none(), hooks);
            var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
            var result = RunFixtures.result(runner.start(new RunPlan(List.of(scenario),
                    RunSettings.constantClosed("work", 1, 1, Duration.ofSeconds(1)))));
            assertEquals(RunOutcome.Status.FAILED, result.status());
            assertEquals(1, setups.get());
            assertEquals(1, result.vuHistory().exits().failed());
            assertEquals("Setup failed", result.failure().cause().getMessage());
        }
    }
}
