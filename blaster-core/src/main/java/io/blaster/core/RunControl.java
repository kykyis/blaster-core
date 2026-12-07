package io.blaster.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.api.Failure;
import io.blaster.api.NamedClients;

final class RunControl {
    private final UUID runId;
    private final VuAdmission slots;
    private final NanoClock clock;
    private final DeadlineTimer timer;
    private final long graceNanos;
    private final long interruptWaitNanos;
    private final HistorySettings history;
    private final NamedClients clients;
    private final ResultCounts.Counter actionCounts = new ResultCounts.Counter();
    private final ResultCounts.Counter iterationCounts = new ResultCounts.Counter();

    private final Map<Long, VuControl> users = new LinkedHashMap<>();
    private final List<ActionResult<?>> actions = new ArrayList<>();
    private final Map<Long, VuResult> confirmed = new LinkedHashMap<>();
    private final List<Failure> cleanupFailures = new ArrayList<>();
    private RunHandle handle;
    private RunOutcome snapshot;
    private RunOutcome.Window window = RunOutcome.Window.NOT_STARTED;
    private RunOutcome.PendingStage stage = RunOutcome.PendingStage.PREPARATION;
    private Failure workFailure;
    private Failure fatal;
    private long windowStart;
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
        this(runId, maxUsers, clock, timer, graceNanos, interruptWaitNanos, HistorySettings.DEFAULT);
    }

    RunControl(UUID runId, int maxUsers, NanoClock clock, DeadlineTimer timer, long graceNanos, long interruptWaitNanos,
               HistorySettings history) {
        this(runId, maxUsers, clock, timer, graceNanos, interruptWaitNanos, history, NamedClients.empty());
    }

    RunControl(UUID runId, int maxUsers, NanoClock clock, DeadlineTimer timer, long graceNanos, long interruptWaitNanos,
               HistorySettings history, NamedClients clients) {
        this.runId = runId;
        this.history = history;
        this.clients = clients;
        slots = new VuAdmission(this, runId, maxUsers, clock);
        this.clock = clock;
        this.timer = timer;
        this.graceNanos = graceNanos;
        this.interruptWaitNanos = interruptWaitNanos;
    }

    NamedClients clients() {
        return clients;
    }

    HistorySettings history() {
        return history;
    }

    void attach(RunHandle handle) {
        this.handle = handle;
    }

    VuAdmission slots() {
        return slots;
    }

    synchronized void register(long id, VuControl user) {
        users.put(id, user);
    }

    synchronized boolean openWindow() {
        if (stopped) {
            return false;
        }
        windowStart = clock.now();
        window = RunOutcome.Window.PARTIAL;
        stage = RunOutcome.PendingStage.VIRTUAL_USERS;
        return true;
    }

    synchronized long windowStart() {
        return windowStart;
    }

    synchronized void discard(long id) {
        var user = users.remove(id);
        if (user != null) {
            user.discard();
        }
    }

    synchronized ScopeResult scopeResult(Failure failure) {
        if (fatal != null) {
            return new ScopeResult(ScopeResult.Status.ABORTED, fatal);
        }
        if (stopped) {
            return new ScopeResult(ScopeResult.Status.STOPPED, failure);
        }
        return new ScopeResult(failure);
    }

    synchronized void confirmExit(long id, VirtualUser<VuResult> user, VuResult result) {
        freezeIfDue();
        slots.release(id, user);
        users.remove(id);
        if (result != null) {
            confirmed.put(id, result);
            cleanupFailures.addAll(result.cleanupFailures());
            if (workFailure == null && result.status() == VuResult.Status.FAILED) {
                workFailure = result.failure();
            }
        }
        if (slots.activeIds().isEmpty()) {
            window = RunOutcome.Window.COMPLETE;
            stage = RunOutcome.PendingStage.CLEANUP;
        }
    }

    synchronized void record(ActionResult<?> action) {
        freezeIfDue();
        if (snapshot == null) {
            actionCounts.record(action.outcome().failure() == null, action.cancelled());
            if (actions.size() < history.actionSamples()) {
                actions.add(history.retainPayloads() ? action : action.summary());
            }
        }
    }

    synchronized void recordIteration(IterationResult iteration) {
        freezeIfDue();
        if (snapshot == null) {
            iterationCounts.record(iteration);
        }
    }

    synchronized void beginCleanup(Failure failure) {
        freezeIfDue();
        if (workFailure == null) {
            workFailure = failure;
        }
        if (window == RunOutcome.Window.PARTIAL) {
            window = RunOutcome.Window.COMPLETE;
        }
        stage = RunOutcome.PendingStage.CLEANUP;
    }

    void abort(Failure failure, VuControl caller) {
        List<InterruptDelivery> signals;
        synchronized (this) {
            if (fatal != null || finished) {
                return;
            }
            freezeIfDue();
            fatal = failure;
            if (!stopped) {
                setStopBoundaries(0);
                scheduleSnapshot();
            }
            signals = reserveSignals(caller);
        }
        deliver(signals);
    }

    synchronized boolean admit(BooleanSupplier condition) {
        return !stopped && condition.getAsBoolean();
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
            scheduleSnapshot();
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

    private void scheduleSnapshot() {
        if (timer != null) {
            timer.schedule(resultAt, this::freezeIfDue);
        }
    }

    private synchronized void freezeIfDue() {
        if (snapshot == null && !finished && resultAt != null && NanoClock.elapsed(resultAt, clock.now()) >= 0) {
            var status = fatal == null ? RunOutcome.Status.STOP_INCOMPLETE : RunOutcome.Status.ABORTED;
            publish(new RunOutcome(runId, status, window, fatal == null ? workFailure : fatal,
                    cleanupFailures, confirmed, actions, slots.activeIds(), stage,
                    actionCounts.snapshot(), iterationCounts.snapshot()));
        }
    }

    private void publish(RunOutcome result) {
        snapshot = result;
        if (handle != null) {
            Thread.startVirtualThread(() -> {
                RunOutcome selected;
                synchronized (this) {
                    selected = snapshot;
                }
                handle.publish(selected);
            });
        }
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

    synchronized List<Failure> finish(CleanupFailures cleanup) {
        freezeIfDue();
        finished = true;
        cleanupFailures.addAll(cleanup.all());
        if (snapshot == null) {
            var primary = fatal == null ? cleanup.primary(workFailure) : fatal;
            var status = fatal != null ? RunOutcome.Status.ABORTED : stopped ? RunOutcome.Status.STOPPED
                    : primary == null ? RunOutcome.Status.COMPLETED : RunOutcome.Status.FAILED;
            publish(new RunOutcome(runId, status, window, primary,
                    cleanupFailures, confirmed, actions, List.of(), null,
                    actionCounts.snapshot(), iterationCounts.snapshot()));
        }
        return List.copyOf(cleanupFailures);
    }
}
