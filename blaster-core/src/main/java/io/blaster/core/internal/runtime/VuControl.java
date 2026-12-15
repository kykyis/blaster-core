package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;

import io.blaster.core.internal.lifecycle.RejectedSubmission;
import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.NanoClock;

public final class VuControl {
    private final Object lock;
    private final NanoClock clock;
    private final Long deadline;
    private String cancellation;
    private DeadlineTimer.Ticket timer;
    private Thread owner;
    private InterruptDelivery pendingSignal;
    private boolean cleaning;
    private boolean retiring;

    public VuControl(Object lock) {
        this(lock, NanoClock.system(), 0, null);
    }

    public VuControl(Object lock, NanoClock clock, long reservedAt, Duration timeout) {
        this.lock = lock;
        this.clock = clock;
        this.deadline = timeout == null ? null : reservedAt + timeout.toNanos();
    }

    boolean retiring() {
        return retiring;
    }

    void retire() {
        retiring = true;
    }

    public Object lock() {
        return lock;
    }

    public void arm(Thread thread, DeadlineTimer deadlines) {
        synchronized (lock) {
            owner = thread;
            if (deadline != null) {
                timer = deadlines.schedule(deadline, () -> cancelAndSignal("VU_DEADLINE"));
            }
        }
    }

    public void cancel(String reason) {
        synchronized (lock) {
            chooseCancellation(reason);
        }
    }

    void cancelAndSignal(String reason) {
        InterruptDelivery signal = reserveSignal(reason);
        if (signal != null) {
            try {
                Thread.startVirtualThread(signal::deliver);
            } catch (RejectedExecutionException rejection) {
                RejectedSubmission.start(signal::deliver, rejection);
            }
        }
    }

    public InterruptDelivery reserveSignal(String reason) {
        synchronized (lock) {
            if (cleaning || cancellation != null) {
                return null;
            }
            chooseCancellation(reason);
            if (owner != null && owner.isAlive()) {
                pendingSignal = new InterruptDelivery(owner);
            }
            return pendingSignal;
        }
    }

    private void chooseCancellation(String reason) {
        if (cancellation == null) {
            cancellation = deadlineReached() ? "VU_DEADLINE" : Objects.requireNonNull(reason, "reason");
        }
    }

    public String currentCancellation() {
        synchronized (lock) {
            if (!cleaning && deadlineReached()) {
                chooseCancellation("VU_DEADLINE");
            }
            if (!cleaning && lock instanceof RunControl run && run.forceDue()) {
                chooseCancellation("RUN_STOP");
            }
            if (Thread.currentThread().isInterrupted()) {
                chooseCancellation("INTERRUPTED");
            }
            return cancellation;
        }
    }

    public Optional<Duration> remainingBudget() {
        if (deadline == null) {
            return Optional.empty();
        }
        return Optional.of(Duration.ofNanos(Math.max(0, NanoClock.elapsed(clock.now(), deadline))));
    }

    public String enterCleanup() {
        return enterCleanup(() -> {
        });
    }

    String enterCleanup(Runnable workEnded) {
        InterruptDelivery signal;
        String reason;
        synchronized (lock) {
            reason = currentCancellation();
            discard();
            workEnded.run();
            signal = pendingSignal;
        }
        if (signal != null) {
            signal.await();
        }
        return reason;
    }

    void discard() {
        synchronized (lock) {
            cleaning = true;
            if (timer != null) {
                timer.cancel();
            }
        }
    }

    private boolean deadlineReached() {
        return deadline != null && NanoClock.elapsed(deadline, clock.now()) >= 0;
    }
}
