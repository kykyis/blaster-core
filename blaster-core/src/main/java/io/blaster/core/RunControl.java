package io.blaster.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import io.blaster.api.Failure;

final class RunControl {
    private final VuAdmission slots;
    private final Map<Long, VuControl> users = new LinkedHashMap<>();
    private final ArrayList<ActionResult<?>> actions = new ArrayList<>();
    private Failure fatal;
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

    synchronized void register(long id, VuControl user) {
        users.put(id, user);
    }

    synchronized void unregister(long id) {
        users.remove(id);
    }

    synchronized void record(ActionResult<?> action) {
        actions.add(action);
    }

    synchronized java.util.List<ActionResult<?>> actions() {
        return java.util.List.copyOf(actions);
    }

    synchronized Failure fatal() {
        return fatal;
    }

    void abort(Failure failure, VuControl caller) {
        var signals = new ArrayList<InterruptDelivery>();
        synchronized (this) {
            if (fatal != null || finished) {
                return;
            }
            fatal = failure;
            stopped = true;
            slots.close();
            for (var user : users.values()) {
                if (user != caller) {
                    var signal = user.reserveSignal("RUN_STOP");
                    if (signal != null) {
                        signals.add(signal);
                    }
                }
            }
        }
        signals.forEach(signal -> Thread.startVirtualThread(signal::deliver));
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
