package io.blaster.core.internal.time;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;

public final class ManualDeadlineTimer implements DeadlineTimer {
    private final List<Task> pending = new ArrayList<>();
    private volatile long now;
    private boolean closed;

    public final NanoClock clock = new NanoClock(() -> now);

    public synchronized void advance(long nanos) {
        if (nanos < 0) {
            throw new IllegalArgumentException("Cannot move time backwards");
        }
        now += nanos;
    }

    public boolean runNextReady() {
        Task next = takeNextReady();
        if (next == null) {
            return false;
        }
        next.callback.run();
        return true;
    }

    private synchronized Task takeNextReady() {
        Task next = null;
        for (Task task : pending) {
            if (NanoClock.elapsed(task.deadline, now) >= 0
                    && (next == null || NanoClock.elapsed(task.deadline, next.deadline) > 0)) {
                next = task;
            }
        }
        if (next != null) {
            pending.remove(next);
        }
        return next;
    }

    @Override
    public synchronized Ticket schedule(long deadline, Runnable callback) {
        if (closed) {
            throw new RejectedExecutionException("Timer is closed");
        }
        var task = new Task(deadline, Objects.requireNonNull(callback, "callback"));
        pending.add(task);
        return () -> cancel(task);
    }

    private synchronized boolean cancel(Task task) {
        return pending.remove(task);
    }

    @Override
    public synchronized void close() {
        closed = true;
        pending.clear();
    }

    private static final class Task {
        final long deadline;
        final Runnable callback;

        Task(long deadline, Runnable callback) {
            this.deadline = deadline;
            this.callback = callback;
        }
    }
}
