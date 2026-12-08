package io.blaster.core.run;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class ClosedScheduleTest {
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
            var outcome = RunFixtures.result(runner.start(new RunPlan(List.of(scenario),
                    RunSettings.constantClosed("work", 1, 1, Duration.ofNanos(25)))));
            assertEquals(3, iterations.get());
            assertEquals(3, outcome.iterationCounts().succeeded());
            assertEquals(1, outcome.vuHistory().exits().total());
        }
    }
}
