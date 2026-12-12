package io.blaster.core.run;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.ClosedRevision;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.RevisionDecision.Status;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class ClosedRevisionTest {
    @Test
    void acceptsOneConcurrentChangeAndActivatesItOnTheCoordinator() throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var scheduled = new LinkedBlockingQueue<Long>();
            var calls = new AtomicInteger();
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var scenario = new ScenarioPlan("work", user -> action("work", context -> {
                calls.incrementAndGet();
                entered.countDown();
                RunFixtures.await(release);
                return true;
            }));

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
            var profile = new ClosedProfile(0, 0, Duration.ofSeconds(1));

            var handle = runner
                    .start(RunPlan.scheduled(List.of(scenario), List.of(ScenarioSchedule.closed("work", profile)), 1));
            try {
                assertEquals(1_000_000_000L, scheduled.poll(5, TimeUnit.SECONDS));
                assertEquals(1_000_000_000L, scheduled.poll(5, TimeUnit.SECONDS));
                var activation = Duration.ofMillis(500);
                assertEquals(Status.INVALID_TARGET,
                        handle.reviseClosed(new ClosedRevision("work", 0, activation, 2)).status());
                assertEquals(Status.INVALID_OFFSET,
                        handle.reviseClosed(new ClosedRevision("work", 0, Duration.ofSeconds(1), 1)).status());
                var start = new CountDownLatch(1);
                var command = new ClosedRevision("work", 0, activation, 1);

                var first = CompletableFuture.supplyAsync(() -> {
                    RunFixtures.await(start);
                    return handle.reviseClosed(command);
                });
                var second = CompletableFuture.supplyAsync(() -> {
                    RunFixtures.await(start);
                    return handle.reviseClosed(command);
                });
                start.countDown();
                var decisions = List.of(first.get(5, TimeUnit.SECONDS).status(),
                        second.get(5, TimeUnit.SECONDS).status());
                assertTrue(decisions.contains(Status.ACCEPTED));
                assertTrue(decisions.contains(Status.STALE_REVISION));
                assertEquals(500_000_000L, scheduled.poll(5, TimeUnit.SECONDS));

                clock.advance(499_999_999);
                assertFalse(clock.runNextReady());
                assertEquals(0, calls.get());
                clock.advance(1);
                assertTrue(clock.runNextReady());
                RunFixtures.await(entered);

                handle.stop();
                assertEquals(Status.NOT_RUNNING,
                        handle.reviseClosed(new ClosedRevision("work", 1, Duration.ofMillis(900), 0)).status());
            } finally {
                release.countDown();
            }
            var applied = RunFixtures.result(handle).scenarioMetrics().get("work").revision().orElseThrow();

            assertEquals(1, applied.revision());
            assertEquals(Duration.ofMillis(500), applied.appliedOffset());
            assertEquals(Duration.ofMillis(500), applied.requestedOffset());
            assertEquals(1, applied.targetUsers());
        }
    }
}
