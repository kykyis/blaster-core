package io.blaster.core.internal.time;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DeadlineTimerTest {
    @Test
    void separatesAdvancingTimeFromDeliveringTheDeadline() {
        try (var timer = new ManualDeadlineTimer()) {
            var calls = new AtomicInteger();
            timer.schedule(10, calls::incrementAndGet);
            var cancelled = timer.schedule(10, calls::incrementAndGet);
            assertFalse(timer.runNextReady());

            timer.advance(10);
            assertEquals(10, timer.clock.now());
            assertEquals(0, calls.get());
            assertTrue(cancelled.cancel());
            assertFalse(cancelled.cancel());
            assertTrue(timer.runNextReady());
            assertFalse(timer.runNextReady());
            assertEquals(1, calls.get());
        }
    }

    @Test
    void closesTheExecutorAndDropsDelayedTasks() throws InterruptedException {
        var clock = NanoClock.system();
        var timer = new ScheduledDeadlineTimer(clock);
        var fired = new CountDownLatch(1);
        var delayed = new CountDownLatch(1);
        try (timer) {
            timer.schedule(clock.now() + Duration.ofDays(1).toNanos(), delayed::countDown);
            assertTrue(timer.schedule(clock.now() + Duration.ofDays(1).toNanos(),
                    delayed::countDown).cancel());
            timer.schedule(clock.now(), fired::countDown);
            assertTrue(fired.await(5, TimeUnit.SECONDS));
        }
        assertEquals(1, delayed.getCount());
        assertThrows(RejectedExecutionException.class, () -> timer.schedule(clock.now(), fired::countDown));
    }
}
