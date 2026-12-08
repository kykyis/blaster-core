package io.blaster.core.run;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.run.plan.ArrivalWait;
import io.blaster.core.run.plan.OpenProfile;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.SchedulingSnapshot;
import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static io.blaster.core.run.result.SchedulingSnapshot.DropReason.*;
import static org.junit.jupiter.api.Assertions.*;

class OpenWindowBoundaryTest {
    @Test
    void stopBeforeTheBoundaryCancelsDueSlotsOnly() throws Exception {
        try (var run = new Fixture(null)) {
            var result = run.stopAt(800);
            assertEquals(4, result.plannedSlots());
            assertEquals(3, result.dueSlots());
            assertEquals(3, result.cancelled());
            assertEquals(Map.of(), result.droppedByReason());
        }
    }

    @Test
    void stopAfterTheBoundaryPreservesSchedulerLateBeforeTimerDelivery() throws Exception {
        try (var run = new Fixture(null)) {
            var result = run.stopAt(1100);
            assertEquals(4, result.dueSlots());
            assertEquals(0, result.cancelled());
            assertEquals(Map.of(SCHEDULER_LATE, 4L), result.droppedByReason());
            var interrupted = result;
            try (var normal = new Fixture(null)) {
                normal.deliverAt(1100);
                assertEquals(interrupted, RunFixtures.result(normal.handle).scheduling().orElseThrow());
            }
        }
    }

    @Test
    void earlyStopCancelsAnArrivalWaitingInFifo() throws Exception {
        try (var run = new Fixture(new ArrivalWait(1, Duration.ofSeconds(1)))) {
            run.queueOne();
            var result = run.stopAt(600);
            assertEquals(1, result.started());
            assertEquals(1, result.cancelled());
            assertEquals(Map.of(), result.droppedByReason());
        }
    }

    @Test
    void stopAtOrAfterTheBoundaryClosesFifoAndPreservesTheUnhandledSuffix() throws Exception {
        for (long millis : new long[]{1000, 1100}) {
            try (var run = new Fixture(new ArrivalWait(1, Duration.ofSeconds(1)))) {
                run.queueOne();
                var result = run.stopAt(millis);
                assertEquals(1, result.started());
                assertEquals(0, result.cancelled());
                assertEquals(Map.of(WINDOW_ENDED, 1L, SCHEDULER_LATE, 2L), result.droppedByReason());
            }
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final ManualDeadlineTimer clock = new ManualDeadlineTimer();
        private final LinkedBlockingQueue<Long> scheduled = new LinkedBlockingQueue<>();
        private final CountDownLatch first = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger starts = new AtomicInteger();
        private final RunHandle handle;

        Fixture(ArrivalWait wait) throws InterruptedException {
            var scenario = new ScenarioPlan("work", user -> action("work", context -> {
                starts.incrementAndGet();
                first.countDown();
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
            handle = runner.start(RunPlan.open(scenario, 1,
                    new OpenProfile(BigDecimal.valueOf(4), Duration.ofSeconds(1)), wait));
            expectTimer(1000);
            expectTimer(125);
        }

        void queueOne() throws InterruptedException {
            deliverAt(125);
            RunFixtures.await(first);
            expectTimer(375);
            deliverAt(375);
            expectTimer(625);
        }

        SchedulingSnapshot stopAt(long millis) throws Exception {
            advanceTo(millis);
            handle.stop();
            release.countDown();
            var outcome = RunFixtures.result(handle);
            var result = outcome.scheduling().orElseThrow();
            handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(result.started(), starts.get());
            assertSame(outcome, RunFixtures.result(handle));
            assertEquals(result.dueSlots(), result.started() + result.dropped() + result.startFailed()
                    + result.cancelled() + result.pending());
            return result;
        }

        void expectTimer(long millis) throws InterruptedException {
            assertEquals(nanos(millis), scheduled.poll(5, TimeUnit.SECONDS));
        }

        void deliverAt(long millis) {
            advanceTo(millis);
            while (clock.runNextReady()) {
                // Deliver all timers that are due at this offset.
            }
        }

        private void advanceTo(long millis) {
            clock.advance(nanos(millis) - clock.clock.now());
        }

        private static long nanos(long millis) {
            return Duration.ofMillis(millis).toNanos();
        }

        @Override
        public void close() {
            release.countDown();
            clock.close();
        }
    }
}
