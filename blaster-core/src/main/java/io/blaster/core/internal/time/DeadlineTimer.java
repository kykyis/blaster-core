package io.blaster.core.internal.time;

public interface DeadlineTimer extends AutoCloseable {
    static DeadlineTimer scheduled(NanoClock clock) {
        return new ScheduledDeadlineTimer(clock);
    }

    Ticket schedule(long deadline, Runnable callback);

    @Override
    void close();

    @FunctionalInterface
    interface Ticket {
        boolean cancel();
    }
}
