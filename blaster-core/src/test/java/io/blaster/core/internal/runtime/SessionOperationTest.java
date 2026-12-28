package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.spi.SessionContext.Cancellation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SessionOperationTest {
    private final ManualDeadlineTimer timer = new ManualDeadlineTimer();
    private final VuControl control = new VuControl(new Object(), timer.clock, 0, Duration.ofNanos(10));
    private final CopyOnWriteArrayList<Cancellation> signals = new CopyOnWriteArrayList<>();

    @Test
    void finishBeforeStopRemovesOnlyThatRegistration() throws Exception {
        control.arm(Thread.currentThread(), timer);
        var completed = control.begin(signals::add);
        timer.advance(9);
        assertTrue(completed.finish().isEmpty());

        try (var active = control.begin(signals::add)) {
            completed.close();
            var delivery = control.reserveSignal("RUN_STOP");
            timer.advance(1);
            assertTrue(timer.runNextReady());

            assertEquals(Optional.of(Cancellation.RUN_STOP), active.finish());
            assertTrue(completed.finish().isEmpty());
            delivery.deliver();
            assertEquals("RUN_STOP", control.enterCleanup());
            assertEquals(Optional.of(Cancellation.RUN_STOP), active.finish());
            assertEquals(java.util.List.of(Cancellation.RUN_STOP), signals);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void expiredBudgetRejectsIoAndWinsAtCompletionBeforeTimerDelivery() throws Exception {
        control.arm(Thread.currentThread(), timer);
        var operation = control.begin(signals::add);
        timer.advance(10);

        assertEquals(Optional.of(Cancellation.VU_DEADLINE), operation.finish());
        timer.advance(1);
        assertThrows(InterruptedException.class, () -> control.begin(signals::add));
        assertTrue(timer.runNextReady());
        assertTrue(signals.isEmpty());
        assertEquals("VU_DEADLINE", control.enterCleanup());
    }

    @Test
    void timerWakesBlockedOwnerOutsideLockAndCleanupWaitsForDelivery() throws Exception {
        var entered = new CountDownLatch(1);
        var signalled = new CountDownLatch(1);
        var task = new FutureTask<>(() -> waitForSignal(entered, signalled));
        var owner = Thread.ofVirtual().unstarted(task);
        control.arm(owner, timer);
        owner.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        assertThrows(IllegalStateException.class, () -> control.begin(signals::add));

        timer.advance(10);
        assertTrue(timer.runNextReady());

        assertEquals(Optional.of(Cancellation.VU_DEADLINE), task.get(5, TimeUnit.SECONDS));
        assertEquals(java.util.List.of(Cancellation.VU_DEADLINE), signals);
        assertNull(control.reserveSignal("RUN_STOP"));
    }

    private Optional<Cancellation> waitForSignal(CountDownLatch entered, CountDownLatch signalled) throws Exception {
        try (var operation = control.begin(reason -> {
            assertFalse(Thread.holdsLock(control.lock()));
            signals.add(reason);
            signalled.countDown();
        })) {
            entered.countDown();
            try {
                assertTrue(signalled.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }

            return operation.finish();
        } finally {
            control.enterCleanup();
        }
    }
}
