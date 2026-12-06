package io.blaster.core;

interface DeadlineTimer extends AutoCloseable {
    Ticket schedule(long deadline, Runnable callback);

    @Override
    void close();

    @FunctionalInterface
    interface Ticket {
        boolean cancel();
    }
}
