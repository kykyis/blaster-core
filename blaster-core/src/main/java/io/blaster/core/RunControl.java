package io.blaster.core;

import java.util.UUID;
import java.util.function.BooleanSupplier;

final class RunControl {
    private final VuAdmission slots;
    private boolean stopped;
    private boolean finished;

    RunControl(UUID runId, int maxUsers) {
        this(runId, maxUsers, NanoClock.system());
    }

    RunControl(UUID runId, int maxUsers, NanoClock clock) {
        slots = new VuAdmission(this, runId, maxUsers, clock);
    }

    VuAdmission slots() {
        return slots;
    }

    synchronized boolean admit(BooleanSupplier condition) {
        return !stopped && condition.getAsBoolean();
    }

    synchronized boolean admit() {
        return !stopped;
    }

    synchronized void stop() {
        if (!finished) {
            stopped = true;
            slots.close();
        }
    }

    synchronized boolean stopped() {
        return stopped;
    }

    synchronized void finish() {
        finished = true;
    }
}
