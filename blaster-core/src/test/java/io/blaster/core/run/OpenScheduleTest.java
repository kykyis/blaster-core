package io.blaster.core.run;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.run.plan.OpenProfile;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class OpenScheduleTest {
    @Test
    void includesTheIdleTailWhenTheLastOpenIterationFinishesEarly() throws Exception {
        assertOpenWindow(600, 1100, 1000);
    }

    @Test
    void includesOverrunningWorkAndExcludesVirtualUserTeardown() throws Exception {
        assertOpenWindow(1200, 1200, 1200);
    }

    private static void assertOpenWindow(long finishAt, long deliverEndAt, long expectedWindow) throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var scheduled = new LinkedBlockingQueue<Long>();
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var cleaning = new CountDownLatch(1);
            var cleanupRelease = new CountDownLatch(1);
            var scenario = openScenario(entered, release, cleaning, cleanupRelease);

            var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> new DeadlineTimer() {
                public Ticket schedule(long deadline, Runnable callback) {
                    var ticket = clock.schedule(deadline, callback);
                    scheduled.add(deadline);
                    return ticket;
                }

                public void close() {
                    clock.close();
                }
            });

            var handle = runner
                    .start(RunPlan.open(scenario, 1, new OpenProfile(BigDecimal.ONE, Duration.ofSeconds(1))));
            try {
                assertEquals(ms(1000), scheduled.poll(5, TimeUnit.SECONDS));
                assertEquals(ms(500), scheduled.poll(5, TimeUnit.SECONDS));

                clock.advance(ms(500));
                assertTrue(clock.runNextReady());
                RunFixtures.await(entered);
                assertEquals(ms(1000), scheduled.poll(5, TimeUnit.SECONDS));
                clock.advance(ms(finishAt - 500));
                release.countDown();
                RunFixtures.await(cleaning);

                clock.advance(ms(deliverEndAt - finishAt));
                while (clock.runNextReady()) {
                    // Deliver the end boundary and wake the driver.
                }

                clock.advance(ms(1000));
            } finally {
                release.countDown();
                cleanupRelease.countDown();
            }
            var metrics = RunFixtures.result(handle).httpMetrics();
            assertEquals(Duration.ofMillis(expectedWindow), metrics.windowDuration().orElseThrow());
            assertEquals(1, metrics.total().completed());
            assertEquals(1000.0 / expectedWindow, metrics.throughput().orElseThrow(), 0.000001);
        }
    }

    private static ScenarioPlan openScenario(CountDownLatch entered, CountDownLatch release,
            CountDownLatch cleaning, CountDownLatch cleanupRelease) {
        var step = Action.measuredProtocolAction("http", "work", (user, invocation) -> {
            entered.countDown();
            RunFixtures.await(release);
            return ActionOutcome.success(true);
        });
        return new ScenarioPlan("work", user -> step, Lifecycle.none(),
                new Lifecycle<>(user -> {
                }, (user, result) -> {
                    cleaning.countDown();
                    RunFixtures.await(cleanupRelease);
                }));
    }

    private static long ms(long millis) {
        return Duration.ofMillis(millis).toNanos();
    }

    @Test
    void opensTwoDistinctUsersAndEachRunsOnlyOneIteration() throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var scheduled = new LinkedBlockingQueue<Long>();
            var calls = new LinkedBlockingQueue<Long>();
            var users = ConcurrentHashMap.<Long>newKeySet();
            var scenario = new ScenarioPlan("work", user -> action("work", context -> {
                users.add(context.vuId());
                calls.add(context.vuId());
                return true;
            }));
            var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> new DeadlineTimer() {
                public Ticket schedule(long deadline, Runnable callback) {
                    var ticket = clock.schedule(deadline, callback);
                    scheduled.add(deadline);
                    return ticket;
                }

                public void close() {
                    clock.close();
                }
            });
            var handle = runner.start(RunPlan.open(scenario, 2,
                    new OpenProfile(BigDecimal.valueOf(2), Duration.ofSeconds(1))));
            assertEquals(1_000_000_000L, scheduled.poll(5, TimeUnit.SECONDS));
            assertEquals(250_000_000L, scheduled.poll(5, TimeUnit.SECONDS));
            clock.advance(250_000_000);
            assertTrue(clock.runNextReady());
            assertEquals(1L, calls.poll(5, TimeUnit.SECONDS));

            assertEquals(750_000_000L, scheduled.poll(5, TimeUnit.SECONDS));
            clock.advance(500_000_000);
            while (clock.runNextReady()) {
                // A notification about a completed user can replace an equivalent timer.
            }
            assertEquals(2L, calls.poll(5, TimeUnit.SECONDS));
            clock.advance(250_000_000);
            while (clock.runNextReady()) {
                // Deliver profile completion and the coordinator wake-up if still armed.
            }
            var result = RunFixtures.result(handle);
            var metrics = result.scheduling().orElseThrow();
            assertEquals(Set.of(1L, 2L), users);
            assertEquals(2, metrics.plannedSlots());
            assertEquals(2, metrics.started());
            assertEquals(2, metrics.iterationsStarted());
            assertEquals(2, metrics.iterations().succeeded());
            assertEquals(0, metrics.pending());
        }
    }
}
