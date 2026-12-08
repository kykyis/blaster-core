package io.blaster.core.run;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.run.plan.OpenProfile;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;
import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class OpenScheduleTest {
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
