package io.blaster.core.internal.time;

import java.util.Objects;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class ScheduledDeadlineTimer implements DeadlineTimer {
    private final NanoClock clock;
    private final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1);

    ScheduledDeadlineTimer(NanoClock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
        executor.setRemoveOnCancelPolicy(true);
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    @Override
    public Ticket schedule(long deadline, Runnable callback) {
        long delay = Math.max(0, NanoClock.elapsed(clock.now(), deadline));
        var future = executor.schedule(callback, delay, TimeUnit.NANOSECONDS);
        return () -> future.cancel(false);
    }

    @Override
    public void close() {
        executor.close();
    }
}
