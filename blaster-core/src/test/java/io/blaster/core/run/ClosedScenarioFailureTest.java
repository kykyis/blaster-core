package io.blaster.core.run;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.RunOutcome;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class ClosedScenarioFailureTest {
    @Test
    void stopsOnlyTheFailedClosedScenarioAndKeepsTheNeighborAfterAnIterationFailure() throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var scheduled = new LinkedBlockingQueue<Long>();
            var failedSetups = new AtomicInteger();
            var setupFailure = new IllegalStateException("Closed user setup failed");
            var failed = failedScenario(failedSetups, setupFailure);
            var secondEntered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var neighbor = neighborScenario(secondEntered, release);

            var shortWindow = Duration.ofMillis(20);
            var longWindow = Duration.ofMillis(100);

            var plan = RunPlan.scheduled(List.of(failed, neighbor), List.of(
                    ScenarioSchedule.closed(failed.id(), new ClosedProfile(1, 1, shortWindow)),
                    ScenarioSchedule.closed(neighbor.id(), new ClosedProfile(1, 1, longWindow))), 2);
            var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), ignored -> new DeadlineTimer() {
                public Ticket schedule(long deadline, Runnable callback) {
                    var ticket = clock.schedule(deadline, callback);
                    scheduled.add(deadline);
                    return ticket;
                }

                public void close() {
                    clock.close();
                }
            });

            var handle = runner.start(plan);
            try {
                assertEquals(longWindow.toNanos(), scheduled.poll(5, TimeUnit.SECONDS));
                RunFixtures.await(secondEntered);
                assertEquals(shortWindow.toNanos(), scheduled.poll(5, TimeUnit.SECONDS));

                clock.advance(shortWindow.toNanos());
                while (clock.runNextReady()) {
                    // Close the failed scenario at its own horizon.
                }

                Long deadline;
                do {
                    deadline = scheduled.poll(5, TimeUnit.SECONDS);
                    assertNotNull(deadline);
                } while (deadline == shortWindow.toNanos());
                assertEquals(longWindow.toNanos(), deadline);
                clock.advance(longWindow.minus(shortWindow).toNanos());
                while (clock.runNextReady()) {
                    // Close the admission window while the second iteration is still in flight.
                }
            } finally {
                release.countDown();
            }

            var outcome = RunFixtures.result(handle);
            assertEquals(1, failedSetups.get());
            assertSame(setupFailure, outcome.scenarios().get(failed.id()).failure().cause());
            assertNeighborCompleted(outcome, neighbor.id());
        }
    }

    private static ScenarioPlan failedScenario(AtomicInteger failedSetups, IllegalStateException setupFailure) {
        return new ScenarioPlan("failed", ignored -> fail("Setup must prevent iteration admission"),
                Lifecycle.none(), new Lifecycle<>(user -> {
                    failedSetups.incrementAndGet();
                    throw setupFailure;
                }, (user, result) -> fail("The failed setup must skip teardown")));
    }

    private static ScenarioPlan neighborScenario(CountDownLatch secondEntered, CountDownLatch release) {
        var neighborCalls = new AtomicInteger();
        var firstUser = new AtomicLong();
        return new ScenarioPlan("neighbor", ignored -> action("work", user -> {
            if (neighborCalls.incrementAndGet() == 1) {
                firstUser.set(user.vuId());
                throw new IllegalStateException("One iteration failed");
            }

            assertEquals(firstUser.get(), user.vuId());

            secondEntered.countDown();
            RunFixtures.await(release);
            return true;
        }));
    }

    private static void assertNeighborCompleted(RunOutcome outcome, String neighborId) {
        assertEquals(ScopeResult.Status.COMPLETED, outcome.scenarios().get(neighborId).status());
        var neighborMetrics = outcome.scenarioMetrics().get(neighborId);
        assertEquals(1, neighborMetrics.startedUsers());
        assertEquals(1, neighborMetrics.iterations().failed());
        assertEquals(1, neighborMetrics.iterations().succeeded());
    }
}
