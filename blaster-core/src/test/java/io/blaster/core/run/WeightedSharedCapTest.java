package io.blaster.core.run;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.run.plan.OpenProfile;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.RunOutcome;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static io.blaster.core.run.result.SchedulingSnapshot.DropReason.NO_VU_SLOT;
import static org.junit.jupiter.api.Assertions.*;

class WeightedSharedCapTest {
    @Test
    void attributesRejectedArrivalsToTheirAssignedMembers() throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var scheduled = new LinkedBlockingQueue<Long>();
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var first = new ScenarioPlan("first", user -> action("hold", ignored -> {
                entered.countDown();
                RunFixtures.await(release);
                return true;
            }));
            var second = new ScenarioPlan("second", user -> fail("Assigned slot must be rejected"));

            var weights = new LinkedHashMap<String, Integer>();
            weights.put("first", 2);
            weights.put("second", 1);
            var profile = new OpenProfile(BigDecimal.valueOf(4), Duration.ofSeconds(1));
            var plan = RunPlan.scheduled(List.of(first, second), ScenarioSchedule.openGroup(weights, profile), 1);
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
                assertEquals(1_000_000_000L, scheduled.poll(5, TimeUnit.SECONDS));
                for (long offset : new long[]{125, 375, 625, 875, 1000}) {
                    assertEquals(Duration.ofMillis(offset).toNanos(), scheduled.poll(5, TimeUnit.SECONDS));
                    clock.advance(Duration.ofMillis(offset).toNanos() - clock.clock.now());
                    while (clock.runNextReady()) {
                        // Deliver the next planned slot or the profile close.
                    }
                    if (offset == 125) {
                        RunFixtures.await(entered);
                    }
                }
            } finally {
                release.countDown();
            }

            var outcome = RunFixtures.result(handle);
            assertAssignedMembers(outcome);
        }
    }

    private static void assertAssignedMembers(RunOutcome outcome) {
        var assignedFirst = outcome.scenarioMetrics().get("first").arrivals().orElseThrow();
        var assignedSecond = outcome.scenarioMetrics().get("second").arrivals().orElseThrow();
        assertEquals(3L, assignedFirst.plannedSlots());
        assertEquals(1L, assignedSecond.plannedSlots());
        assertEquals(1L, assignedFirst.started());
        assertEquals(0L, assignedSecond.started());
        assertEquals(Map.of(NO_VU_SLOT, 2L), assignedFirst.droppedByReason());
        assertEquals(Map.of(NO_VU_SLOT, 1L), assignedSecond.droppedByReason());
    }
}
