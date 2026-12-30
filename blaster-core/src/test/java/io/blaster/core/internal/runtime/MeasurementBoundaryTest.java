package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import io.blaster.core.internal.execution.ActionObserver;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.RunOutcome;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MeasurementBoundaryTest {
    private enum Phase {
        START, ATTEMPT, FINISH
    }

    @Test
    void admitsStartOnceForBothRows() throws Exception {
        checkBoundary(Phase.START);
    }

    @Test
    void admitsAttemptOnceForBothRows() throws Exception {
        checkBoundary(Phase.ATTEMPT);
    }

    @Test
    void admitsFinishOnceForBothRows() throws Exception {
        checkBoundary(Phase.FINISH);
    }

    private void checkBoundary(Phase phase) throws Exception {
        checkPhase(phase, 9, 9);
        checkPhase(phase, 10, 10);
        checkPhase(phase, 9, 10);
    }

    private void checkPhase(Phase phase, long first, long second) throws Exception {
        var fixture = new Fixture();
        var observer = fixture.run.actionObserver("orders");
        var call = phase == Phase.START ? null : observer.start("http", "get");
        if (phase == Phase.FINISH) {
            call.attempt();
        }

        fixture.run.stop();
        fixture.advance(first, second);
        switch (phase) {
            case START -> observer.start("http", "get");
            case ATTEMPT -> call.attempt();
            case FINISH -> call.finish(ActionObserver.Status.SUCCESS, null, 9);
        }

        var outcome = fixture.finish();
        var total = outcome.httpMetrics().total();
        assertEquals(total, outcome.scenarioMetrics().get("orders").http().total());
        assertEquals(0, outcome.scenarioMetrics().get("payments").http().total().started());

        long accepted = first < 10 ? 1 : 0;
        assertEquals(phase == Phase.START ? accepted : 1, total.started());
        assertEquals(phase == Phase.ATTEMPT ? accepted : phase == Phase.FINISH ? 1 : 0, total.attempts());
        assertEquals(phase == Phase.FINISH ? accepted : 0, total.successes());
    }

    @Test
    void keepsIndependentCallsAndIgnoresLateCallbacks() throws Exception {
        var fixture = new Fixture();
        var first = fixture.run.actionObserver("orders").start("http", "get");
        var second = fixture.run.actionObserver("payments").start("http", "get");
        var global = fixture.run.actionObserver("other").start("http", "get");

        first.attempt();
        first.attempt();
        first.finish(ActionObserver.Status.SUCCESS, null, 1);
        assertThrows(IllegalStateException.class, () -> first.finish(ActionObserver.Status.SUCCESS, null, 2));
        global.attempt();
        fixture.run.stop();
        fixture.advance(10, 10);
        global.finish(ActionObserver.Status.SUCCESS, null, 10);

        var outcome = fixture.finish();
        second.attempt();
        second.finish(ActionObserver.Status.SUCCESS, null, 11);

        var total = outcome.httpMetrics().total();
        assertEquals(3, total.started());
        assertEquals(2, total.attempts());
        assertEquals(1, total.successes());
        assertEquals(1, outcome.scenarioMetrics().get("orders").http().total().attempts());
        assertEquals(1, outcome.scenarioMetrics().get("payments").http().total().unfinished());
    }

    private static final class Fixture {
        private final AtomicLong time = new AtomicLong();
        private final AtomicLong next = new AtomicLong();
        private final NanoClock clock = new NanoClock(() -> time.getAndSet(next.get()));
        private final RunControl run = new RunControl(UUID.randomUUID(), 1, clock, null, 0, 10);
        private final CompletableFuture<RunOutcome> outcome = new CompletableFuture<>();

        Fixture() {
            run.attach(outcome::complete);
            var profile = new ClosedProfile(1, 1, Duration.ofSeconds(1));
            run.configureSchedules(List.of(ScenarioSchedule.closed("orders", profile),
                    ScenarioSchedule.closed("payments", profile)));
            assertTrue(run.openWindow());
        }

        void advance(long first, long second) {
            time.set(first);
            next.set(second);
        }

        RunOutcome finish() throws Exception {
            advance(10, 10);
            run.finish();
            return outcome.get(5, TimeUnit.SECONDS);
        }
    }
}
