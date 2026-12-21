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
import io.blaster.core.run.result.LatencySummary.Value;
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

    @Test
    void reportsQueueFullExactExpiryAndWindowEndSeparately() throws Exception {
        try (var run = new Fixture(new ArrivalWait(1, Duration.ofMillis(300)))) {
            run.queueOne();
            run.deliverAt(625);
            run.expectTimer(675);
            run.deliverAt(675);
            run.expectTimer(875);
            run.deliverAt(875);
            run.expectTimer(1000);
            run.deliverAt(1000);

            var result = run.finish();

            assertEquals(1, result.started());
            assertEquals(0, result.pending());
            assertEquals(Map.of(QUEUE_FULL, 1L, QUEUE_EXPIRED, 1L, WINDOW_ENDED, 1L), result.droppedByReason());
        }
    }

    @Test
    void startsTheOldestWaitingArrivalWhenTheActiveUserExits() throws Exception {
        try (var run = new Fixture(new ArrivalWait(2, Duration.ofSeconds(1)), 2000)) {
            run.queueOne();
            run.deliverAt(625);
            run.expectTimer(875);
            run.advanceTo(1000);
            run.release.countDown();
            RunFixtures.await(run.second);

            var result = run.stopAt(1000);

            assertEquals(2, result.started());
            var delay = assertInstanceOf(Value.class, result.startDelay().p95());
            assertTrue(delay.micros() >= 625_000 && delay.micros() < 626_000, () -> "Unexpected delay: " + delay);

            assertEquals(4, result.recentPressure().getFirst().plannedDue());
            assertEquals(1, result.recentPressure().getFirst().started());
            assertEquals(0, result.recentPressure().getLast().plannedDue());
            assertEquals(1, result.recentPressure().getLast().started());
        }
    }

    @Test
    void queuedArrivalWithEarlierDeadlineExpiresWithoutTimerDelivery() throws Exception {
        try (var run = new Fixture(new ArrivalWait(1, Duration.ofMillis(300)))) {
            run.queueOne();
            var result = run.stopAt(1100);
            assertEquals(1, result.started());
            assertEquals(0, result.pending());
            assertEquals(Map.of(QUEUE_EXPIRED, 1L, SCHEDULER_LATE, 2L), result.droppedByReason());
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final ManualDeadlineTimer clock = new ManualDeadlineTimer();
        private final LinkedBlockingQueue<Long> scheduled = new LinkedBlockingQueue<>();
        private final CountDownLatch first = new CountDownLatch(1);
        private final CountDownLatch second = new CountDownLatch(1);
        private final CountDownLatch releaseSecond = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger starts = new AtomicInteger();
        private final RunHandle handle;

        Fixture(ArrivalWait wait) throws InterruptedException {
            this(wait, 1000);
        }

        Fixture(ArrivalWait wait, long horizon) throws InterruptedException {
            var scenario = new ScenarioPlan("work", user -> action("work", context -> {
                if (starts.incrementAndGet() == 1) {
                    first.countDown();
                    RunFixtures.await(release);
                } else {
                    second.countDown();
                    RunFixtures.await(releaseSecond);
                }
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
                    new OpenProfile(BigDecimal.valueOf(4), Duration.ofMillis(horizon)), wait));
            expectTimer(horizon);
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
            return finish();
        }

        SchedulingSnapshot finish() throws Exception {
            release.countDown();
            releaseSecond.countDown();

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
            releaseSecond.countDown();
            clock.close();
        }
    }
}
