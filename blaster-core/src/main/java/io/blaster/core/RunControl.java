package io.blaster.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import io.blaster.api.Failure;

final class RunControl {
    private final VuAdmission slots;
    private final NanoClock clock;
    private final DeadlineTimer timer;
    private final long graceNanos;
    private final long interruptWaitNanos;

    private final Map<Long, VuControl> users = new LinkedHashMap<>();
    private final List<ActionResult<?>> actions = new ArrayList<>();
    private Failure fatal;
    private boolean stopped;
    private boolean finished;
    private Long forceAt;
    private Long resultAt;
    private Thread preparing;
    private InterruptDelivery preparationSignal;

    RunControl(UUID runId, int maxUsers) {
        this(runId, maxUsers, NanoClock.system(), null, 0, 0);
    }

    RunControl(UUID runId, int maxUsers, NanoClock clock, DeadlineTimer timer, long graceNanos, long interruptWaitNanos) {
        slots = new VuAdmission(this, runId, maxUsers, clock);
        this.clock = clock;
        this.timer = timer;
        this.graceNanos = graceNanos;
        this.interruptWaitNanos = interruptWaitNanos;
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

    synchronized List<ActionResult<?>> actions() {
        return List.copyOf(actions);
    }

    synchronized Failure fatal() {
        return fatal;
    }

    void abort(Failure failure, VuControl caller) {
        List<InterruptDelivery> signals;
        synchronized (this) {
            if (fatal != null || finished) {
                return;
            }
            fatal = failure;
            if (!stopped) {
                setStopBoundaries(0);
            }
            signals = reserveSignals(caller);
        }
        deliver(signals);
    }

    synchronized boolean admit(BooleanSupplier condition) {
        return !stopped && condition.getAsBoolean();
    }

    synchronized boolean admit() {
        return !stopped;
    }

    synchronized boolean beginPreparation() {
        if (stopped) {
            return false;
        }
        preparing = Thread.currentThread();
        return true;
    }

    void endPreparation() {
        InterruptDelivery signal;
        synchronized (this) {
            preparing = null;
            signal = preparationSignal;
            preparationSignal = null;
        }
        if (signal != null) {
            signal.await();
        }
    }

    synchronized void stop() {
        if (stopped || finished) {
            return;
        }
        setStopBoundaries(graceNanos);
        if (timer != null) {
            timer.schedule(forceAt, this::forceStop);
        }
    }

    private void setStopBoundaries(long grace) {
        stopped = true;
        slots.close();
        forceAt = clock.now() + grace;
        resultAt = forceAt + interruptWaitNanos;
    }

    synchronized boolean forceDue() {
        return fatal != null || forceAt != null && NanoClock.elapsed(forceAt, clock.now()) >= 0;
    }

    synchronized Long resultAt() {
        return resultAt;
    }

    private void forceStop() {
        List<InterruptDelivery> signals;
        synchronized (this) {
            if (finished || !forceDue()) {
                return;
            }
            signals = reserveSignals(null);
        }
        deliver(signals);
    }

    private List<InterruptDelivery> reserveSignals(VuControl caller) {
        var signals = new ArrayList<InterruptDelivery>();
        for (var user : users.values()) {
            if (user != caller) {
                var signal = user.reserveSignal("RUN_STOP");
                if (signal != null) {
                    signals.add(signal);
                }
            }
        }
        if (preparing != null && preparationSignal == null && preparing != Thread.currentThread()) {
            preparationSignal = new InterruptDelivery(preparing);
            signals.add(preparationSignal);
        }
        return signals;
    }

    private static void deliver(List<InterruptDelivery> signals) {
        signals.forEach(signal -> Thread.startVirtualThread(signal::deliver));
    }

    synchronized boolean stopped() {
        return stopped;
    }

    synchronized void finish() {
        finished = true;
    }
}
