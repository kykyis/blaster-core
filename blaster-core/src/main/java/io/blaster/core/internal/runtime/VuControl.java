package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.spi.SessionContext;

public final class VuControl implements SessionContext {
    private final Object lock;
    private final NanoClock clock;
    private final Long deadline;
    private String cancellation;
    private DeadlineTimer.Ticket timer;
    private Thread owner;
    private InterruptDelivery pendingSignal;
    private ActiveOperation active;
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
            signal.submit(Thread::startVirtualThread);
        }
    }

    public InterruptDelivery reserveSignal(String reason) {
        synchronized (lock) {
            if (cleaning || cancellation != null) {
                return null;
            }
            chooseCancellation(reason);
            if (owner != null && owner.isAlive()) {
                var wakeup = active == null ? null : active.cancel(Cancellation.valueOf(cancellation));
                pendingSignal = new InterruptDelivery(owner, wakeup);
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
            if ((owner == null || Thread.currentThread() == owner) && Thread.currentThread().isInterrupted()) {
                chooseCancellation("INTERRUPTED");
            }
            return cancellation;
        }
    }

    @Override
    public Operation begin(Consumer<Cancellation> wakeup) throws InterruptedException {
        Objects.requireNonNull(wakeup, "wakeup");

        synchronized (lock) {
            if (Thread.currentThread() != owner || cleaning || active != null) {
                throw new IllegalStateException("Expected an idle session on the active user thread");
            }

            var reason = currentCancellation();
            if (reason != null) {
                throw new InterruptedException(reason);
            }

            active = new ActiveOperation(wakeup);
            return active;
        }
    }

    private final class ActiveOperation implements Operation {
        private Consumer<Cancellation> wakeup;
        private Cancellation result;

        ActiveOperation(Consumer<Cancellation> wakeup) {
            this.wakeup = wakeup;
        }

        // Reserve delivery under the run lock. Only the signal helper invokes the callback.
        Runnable cancel(Cancellation reason) {
            var callback = wakeup;
            result = reason;
            active = null;
            wakeup = null;
            return () -> callback.accept(reason);
        }

        @Override
        public Optional<Cancellation> finish() {
            synchronized (lock) {
                if (active == this) {
                    var reason = currentCancellation();
                    result = reason == null ? null : Cancellation.valueOf(reason);
                    active = null;
                    wakeup = null;
                }
                return Optional.ofNullable(result);
            }
        }
    }

    @Override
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
            if (active != null) {
                active.finish();
            }
            discard();
            workEnded.run();
            signal = pendingSignal;
        }
        if (signal != null) {
            var failure = signal.await();
            if (failure != null && lock instanceof RunControl run) {
                run.interruptFailed(failure, true);
            }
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
