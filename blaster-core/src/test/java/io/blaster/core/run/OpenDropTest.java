package io.blaster.core.run;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.run.plan.OpenProfile;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.LatencySummary;
import io.blaster.core.run.result.SchedulingSnapshot;
import io.blaster.core.run.result.SchedulingSnapshot.DropReason;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class OpenDropTest {
    @Test
    void dropsTheOldRangeWithoutBurstAndDistinguishesAnOccupiedSlot() throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var scheduled = new LinkedBlockingQueue<Long>();
            var release = new CountDownLatch(1);
            var started = new CountDownLatch(1);
            var visits = new AtomicInteger();
            var scenario = new ScenarioPlan("work", user -> action("work", context -> {
                visits.incrementAndGet();
                started.countDown();
                RunFixtures.await(release);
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

            var handle = runner.start(RunPlan.open(scenario, 1,
                    new OpenProfile(BigDecimal.valueOf(4), Duration.ofSeconds(1)))
                    .withStartDelayThreshold(Duration.ofMillis(4)));
            try {
                assertEquals(1_000_000_000L, scheduled.poll(5, TimeUnit.SECONDS));
                assertEquals(125_000_000L, scheduled.poll(5, TimeUnit.SECONDS));

                clock.advance(630_000_000);
                assertTrue(clock.runNextReady());
                RunFixtures.await(started);
                assertEquals(875_000_000L, scheduled.poll(5, TimeUnit.SECONDS));

                clock.advance(245_000_000);
                assertTrue(clock.runNextReady());
                assertEquals(1_000_000_000L, scheduled.poll(5, TimeUnit.SECONDS));

                clock.advance(125_000_000);
                while (clock.runNextReady()) {
                    // Drain the scheduled deadlines at the end of the window.
                }
            } finally {
                release.countDown();
            }

            var result = RunFixtures.result(handle).scheduling().orElseThrow();
            assertMetrics(result, visits);
        }
    }

    private static void assertMetrics(SchedulingSnapshot result, AtomicInteger visits) {
        assertEquals(4, result.dueSlots());
        assertEquals(1, result.started());
        assertEquals(2, result.droppedByReason().get(DropReason.SCHEDULER_LATE));
        assertEquals(1, result.droppedByReason().get(DropReason.NO_VU_SLOT));
        assertEquals(0, result.pending());
        assertEquals(1, visits.get());

        var pressure = result.recentPressure().getFirst();
        assertEquals(1, pressure.capacityBlocked());
        assertEquals(2, pressure.schedulerLate());
        assertEquals(1, pressure.delayedStarts());

        var timing = result.scheduledToIterationEnd();
        assertEquals(1, timing.observed());
        assertEquals(0, timing.withoutTimestamp());
        assertInstanceOf(LatencySummary.Value.class, timing.latency().p95());
    }
}
