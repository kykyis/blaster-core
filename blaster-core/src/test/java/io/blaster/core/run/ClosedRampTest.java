package io.blaster.core.run;

import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class ClosedRampTest {
    @Test
    void drainsTheActiveIterationAtZeroTargetAndWaitsForTheProfileEnd() throws Exception {
        try (var clock = new ManualDeadlineTimer()) {
            var scheduled = new LinkedBlockingQueue<Long>();
            var release = new CountDownLatch(1);
            var entered = new CountDownLatch(1);
            var cleaning = new CountDownLatch(1);
            var calls = new AtomicInteger();

            var scenario = new ScenarioPlan("work", user -> action("work", context -> {
                calls.incrementAndGet();
                entered.countDown();
                RunFixtures.await(release);
                return true;
            }), Lifecycle.none(), new Lifecycle<>(user -> {
            }, (user, result) -> cleaning.countDown()));

            var runner = new Runner(clock.clock, Thread.ofVirtual().factory(),
                    time -> recordingTimer(clock, scheduled));
            var handle = runner.start(RunPlan.closed(scenario, 1, new ClosedProfile(1, 0, Duration.ofNanos(100))));
            try {
                RunFixtures.await(entered);
                assertEquals(100L, scheduled.poll(5, TimeUnit.SECONDS));
                assertEquals(1L, scheduled.poll(5, TimeUnit.SECONDS));
                clock.advance(1);
                assertTrue(clock.runNextReady());
                assertEquals(100L, scheduled.poll(5, TimeUnit.SECONDS));
                assertFalse(handle.outcome().toCompletableFuture().isDone());
            } finally {
                release.countDown();
            }

            RunFixtures.await(cleaning);
            clock.advance(109);
            while (clock.runNextReady()) {
                // Both the admission boundary and the driver can observe the end.
            }

            var result = RunFixtures.result(handle);
            assertEquals(Duration.ofNanos(100), result.httpMetrics().windowDuration().orElseThrow());
            assertTrue(
                    io.blaster.core.run.result.ConsoleReport.format(result).contains("CLOSED peak_target=1 target=0"));
            assertEquals(1, calls.get());
            assertEquals(1, result.iterationCounts().succeeded());
            handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    private static DeadlineTimer recordingTimer(ManualDeadlineTimer clock, BlockingQueue<Long> scheduled) {
        return new DeadlineTimer() {
            public Ticket schedule(long deadline, Runnable callback) {
                var ticket = clock.schedule(deadline, callback);
                scheduled.add(deadline);
                return ticket;
            }

            public void close() {
                clock.close();
            }
        };
    }
}
