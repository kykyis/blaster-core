package io.blaster.core;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

final class VuControl {
    final Object lock;
    private final NanoClock clock;
    private final Long deadline;
    private String cancellation;
    private DeadlineTimer.Ticket timer;
    private Thread owner;
    private boolean cleaning;

    VuControl(Object lock) {
        this(lock, NanoClock.system(), 0, null);
    }

    VuControl(Object lock, NanoClock clock, long reservedAt, Duration timeout) {
        this.lock = lock;
        this.clock = clock;
        this.deadline = timeout == null ? null : reservedAt + timeout.toNanos();
    }

    void arm(Thread thread, DeadlineTimer deadlines) {
        synchronized (lock) {
            owner = thread;
            if (deadline != null) {
                timer = deadlines.schedule(deadline, () -> cancelAndSignal("VU_DEADLINE"));
            }
        }
    }

    void cancel(String reason) {
        synchronized (lock) {
            chooseCancellation(reason);
        }
    }

    void cancelAndSignal(String reason) {
        Thread thread;
        synchronized (lock) {
            if (cleaning || cancellation != null) {
                return;
            }
            chooseCancellation(reason);
            thread = owner;
        }
        if (thread != null && thread.isAlive()) {
            Thread.startVirtualThread(thread::interrupt);
        }
    }

    private void chooseCancellation(String reason) {
        if (cancellation == null) {
            cancellation = deadlineReached() ? "VU_DEADLINE" : Objects.requireNonNull(reason, "reason");
        }
    }

    String currentCancellation() {
        synchronized (lock) {
            if (!cleaning && deadlineReached()) {
                chooseCancellation("VU_DEADLINE");
            }
            if (Thread.currentThread().isInterrupted()) {
                chooseCancellation("INTERRUPTED");
            }
            return cancellation;
        }
    }

    Optional<Duration> remainingBudget() {
        if (deadline == null) {
            return Optional.empty();
        }
        return Optional.of(Duration.ofNanos(Math.max(0, NanoClock.elapsed(clock.now(), deadline))));
    }

    String enterCleanup() {
        synchronized (lock) {
            String reason = currentCancellation();
            cleaning = true;
            if (timer != null) {
                timer.cancel();
            }
            return reason;
        }
    }

    private boolean deadlineReached() {
        return deadline != null && NanoClock.elapsed(deadline, clock.now()) >= 0;
    }
}
