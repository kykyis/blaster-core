package io.blaster.core.run;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.plan.OpenProfile;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.ConsoleReport;
import io.blaster.core.run.result.RunOutcome;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class IndependentScheduleTest {
    @Test
    void sharesOneSlotAndRotatesPriorityAtSimultaneousArrivals() throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var scheduled = new LinkedBlockingQueue<Long>();
            var calls = new LinkedBlockingQueue<String>();
            var closed = new LinkedBlockingQueue<String>();
            var releaseSecond = new CountDownLatch(1);
            var plan = RunPlan.scheduled(scenarios(calls, closed, releaseSecond), List.of(
                    ScenarioSchedule.open("first", new OpenProfile(BigDecimal.TWO, Duration.ofSeconds(1))),
                    ScenarioSchedule.open("second", new OpenProfile(BigDecimal.TWO, Duration.ofSeconds(2)))), 1);
            var runner = recordingRunner(clock, scheduled);

            var handle = runner.start(plan);
            assertEquals(2_000_000_000L, scheduled.poll(5, TimeUnit.SECONDS));
            assertEquals(250_000_000L, scheduled.poll(5, TimeUnit.SECONDS));

            clock.advance(250_000_000L);
            assertTrue(clock.runNextReady());
            assertEquals("first", calls.poll(5, TimeUnit.SECONDS));
            assertEquals(750_000_000L, scheduled.poll(5, TimeUnit.SECONDS));
            assertEquals(750_000_000L, scheduled.poll(5, TimeUnit.SECONDS));

            clock.advance(500_000_000L);
            assertTrue(clock.runNextReady());
            assertEquals("second", calls.poll(5, TimeUnit.SECONDS));
            assertEquals(1_000_000_000L, scheduled.poll(5, TimeUnit.SECONDS));

            releaseSecond.countDown();
            assertEquals(1_000_000_000L, scheduled.poll(5, TimeUnit.SECONDS));
            clock.advance(250_000_000L);
            while (clock.runNextReady()) {
                // Close the shorter profile.
            }
            assertEquals("first", closed.poll(5, TimeUnit.SECONDS));

            Long deadline;
            do {
                deadline = scheduled.poll(5, TimeUnit.SECONDS);
                assertNotNull(deadline);
            } while (deadline == 1_000_000_000L);
            assertEquals(1_250_000_000L, deadline);
            clock.advance(250_000_000L);
            while (clock.runNextReady()) {
                // A user-exit notification may replace the timer for the next arrival.
            }
            assertEquals("second", calls.poll(5, TimeUnit.SECONDS));

            clock.advance(750_000_000L);
            while (clock.runNextReady()) {
                // Complete the shared work window.
            }

            var outcome = RunFixtures.result(handle);
            assertOutcome(outcome, closed, calls);
        }
    }

    private static List<ScenarioPlan> scenarios(LinkedBlockingQueue<String> calls, LinkedBlockingQueue<String> closed,
            CountDownLatch releaseSecond) {
        var first = scenario("first", calls, closed);
        var second = secondScenario(calls, closed, releaseSecond);
        var unused = unusedScenario();
        return List.of(unused, second, first);
    }

    private static void assertOutcome(RunOutcome outcome, LinkedBlockingQueue<String> closed,
            LinkedBlockingQueue<String> calls) {
        assertEquals(List.of("first", "second"), List.copyOf(outcome.scenarios().keySet()));
        assertEquals(ScopeResult.Status.FAILED, outcome.scenarios().get("first").status());
        assertEquals(ScopeResult.Status.COMPLETED, outcome.scenarios().get("second").status());
        assertEquals(List.of("second"), List.copyOf(closed));
        assertTrue(calls.isEmpty());
        assertReport(outcome);
        assertMetrics(outcome);
    }

    private static ScenarioPlan secondScenario(LinkedBlockingQueue<String> calls, LinkedBlockingQueue<String> closed,
            CountDownLatch releaseSecond) {
        return new ScenarioPlan("second", user -> action("work", ignored -> {
            calls.add("second");
            RunFixtures.await(releaseSecond);
            return true;
        }), new Lifecycle<>(scope -> {
        }, (scope, result) -> closed.add("second")), Lifecycle.none());
    }

    private static ScenarioPlan unusedScenario() {
        return new ScenarioPlan("unused", user -> fail("Unselected scenario must not run"),
                new Lifecycle<>(scope -> fail("Unselected setup must not run"), (scope, result) -> {
                }),
                Lifecycle.none());
    }

    private static Runner recordingRunner(ManualDeadlineTimer clock, LinkedBlockingQueue<Long> scheduled) {
        return new Runner(clock.clock, Thread.ofVirtual().factory(), ignored -> new DeadlineTimer() {
            public Ticket schedule(long deadline, Runnable callback) {
                var ticket = clock.schedule(deadline, callback);
                scheduled.add(deadline);
                return ticket;
            }

            public void close() {
                clock.close();
            }
        });
    }

    private static ScenarioPlan scenario(String id, LinkedBlockingQueue<String> calls,
            LinkedBlockingQueue<String> closed) {
        return new ScenarioPlan(id, user -> {
            calls.add(id);
            if (id.equals("first")) {
                throw new IllegalStateException("First scenario failed");
            }
            return action("work", ignored -> true);
        }, new Lifecycle<>(scope -> {
        }, (scope, result) -> closed.add(id)), Lifecycle.none());
    }

    private static void assertReport(RunOutcome outcome) {
        var report = ConsoleReport.format(outcome);

        assertTrue(report.contains("SCENARIO \"first\" mode=open status=FAILED profile=1.000 s"));
        assertTrue(report.contains("SCENARIO \"second\" mode=open status=COMPLETED profile=2.000 s"));
        assertTrue(report.contains("NO_VU_SLOT="));
        assertTrue(report.contains("scheduled_to_iteration_end samples="));
        assertTrue(report.contains("HTTP started=0"));
    }

    private static void assertMetrics(RunOutcome outcome) {
        var left = outcome.scenarioMetrics().get("first");
        var right = outcome.scenarioMetrics().get("second");

        assertEquals(Duration.ofSeconds(1), left.profileDuration());
        assertEquals(Duration.ofSeconds(2), right.profileDuration());
        assertEquals(1, left.peakOccupied());
        assertEquals(1, right.peakOccupied());
        assertEquals(1, left.arrivals().orElseThrow().started());
        assertEquals(2, right.arrivals().orElseThrow().started());
        assertEquals(6, outcome.scheduling().orElseThrow().plannedSlots());
        assertEquals(left.iterations().total() + right.iterations().total(), outcome.iterationCounts().total());
    }
}
