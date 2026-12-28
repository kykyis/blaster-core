package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import io.blaster.api.context.NamedClients;
import io.blaster.api.data.NamedDataPools;
import io.blaster.api.failure.Failure;
import io.blaster.core.internal.data.PoolBindings;
import io.blaster.core.internal.data.PoolCancellation;
import io.blaster.core.internal.execution.ActionObserver;
import io.blaster.core.internal.lifecycle.CleanupFailures;
import io.blaster.core.internal.lifecycle.RejectedSubmission;
import io.blaster.core.internal.lifecycle.ScenarioScope;
import io.blaster.core.internal.measurement.HttpMeasurements;
import io.blaster.core.internal.runtime.OpenMeasurements.Arrival;
import io.blaster.core.internal.state.RunSharedState;
import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.plan.ArrivalWait;
import io.blaster.core.run.plan.ClosedRevision;
import io.blaster.core.run.plan.HistorySettings;
import io.blaster.core.run.plan.OpenProfile;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.ActionResult;
import io.blaster.core.run.result.HttpMetricsSnapshot;
import io.blaster.core.run.result.IterationResult;
import io.blaster.core.run.result.RevisionDecision;
import io.blaster.core.run.result.RevisionDecision.Status;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.core.run.result.ScenarioMetrics;
import io.blaster.core.run.result.SchedulingSnapshot;
import io.blaster.core.run.result.SchedulingSnapshot.DropReason;
import io.blaster.core.run.result.VuHistory;
import io.blaster.core.run.result.VuResult;

public final class RunControl {
    private final UUID runId;
    private final VuAdmission slots;
    private final int maxUsers;
    private final NanoClock clock;
    private final DeadlineTimer timer;
    private final long graceNanos;
    private final long interruptWaitNanos;
    private final HistorySettings history;
    private final NamedClients clients;
    private SessionBindings sessions;
    private final PoolCancellation poolCancellation = new PoolCancellation();
    private PoolBindings poolBindings;
    private RunSharedState sharedState;
    private NamedDataPools pools = NamedDataPools.empty();
    private final HttpMeasurements measurements = new HttpMeasurements(this, this::acceptingMeasurementEvents);
    private final int vuSampleLimit;
    private final ResultCounter userExits = new ResultCounter();
    private long vuCleanupFailures;
    private final ResultCounter actionCounts = new ResultCounter();
    private final ResultCounter iterationCounts = new ResultCounter();

    private final Map<String, ScenarioMeasurements> scenarioMetrics = new LinkedHashMap<>();
    private final Map<Long, String> scenarioByUser = new LinkedHashMap<>();
    private final Map<String, Failure> scenarioFailures = new LinkedHashMap<>();
    private final Map<String, ScopeResult> scenarioResults = new LinkedHashMap<>();
    private final Set<Long> working = new HashSet<>();
    private final LinkedHashMap<Long, VuControl> users = new LinkedHashMap<>();
    private final List<ActionResult<?>> actions = new ArrayList<>();
    private final Map<Long, VuResult> confirmed = new LinkedHashMap<>();
    private final List<Failure> cleanupFailures = new ArrayList<>();
    private final Set<Failure> sampledVuCleanup = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    private Consumer<RunOutcome> publisher;
    private Runnable wakeDriver = () -> {
    };
    private RunOutcome snapshot;
    private RunOutcome.Window window = RunOutcome.Window.NOT_STARTED;
    private RunOutcome.PendingStage stage = RunOutcome.PendingStage.PREPARATION;
    private Failure workFailure;
    private Failure fatal;
    private long windowStart;
    private Long windowEnd;
    private Long lastWorkEnd;
    private boolean admissionsComplete;
    private Long profileEnd;
    private Long admissionEnd;
    private boolean stopped;
    private long stoppedAt;
    private OpenMeasurements open;
    private boolean finished;
    private Long forceAt;
    private Long resultAt;
    private Thread preparing;
    private InterruptDelivery preparationSignal;

    public RunControl(UUID runId, int maxUsers) {
        this(runId, maxUsers, NanoClock.system(), null, 0, 0);
    }

    public RunControl(UUID runId, int maxUsers, NanoClock clock, DeadlineTimer timer, long graceNanos,
            long interruptWaitNanos) {
        this(runId, maxUsers, clock, timer, graceNanos, interruptWaitNanos, HistorySettings.DEFAULT);
    }

    public RunControl(UUID runId, int maxUsers, NanoClock clock, DeadlineTimer timer, long graceNanos,
            long interruptWaitNanos,
            HistorySettings history) {
        this(runId, maxUsers, clock, timer, graceNanos, interruptWaitNanos, history, NamedClients.empty());
    }

    public RunControl(UUID runId, int maxUsers, NanoClock clock, DeadlineTimer timer, long graceNanos,
            long interruptWaitNanos,
            HistorySettings history, NamedClients clients) {
        this(runId, maxUsers, clock, timer, graceNanos, interruptWaitNanos, history, clients, Integer.MAX_VALUE);
    }

    public RunControl(UUID runId, int maxUsers, NanoClock clock, DeadlineTimer timer, long graceNanos,
            long interruptWaitNanos,
            HistorySettings history, NamedClients clients, int vuSampleLimit) {
        this(runId, maxUsers, clock, timer, graceNanos, interruptWaitNanos, history, clients, vuSampleLimit, null);
    }

    public RunControl(UUID runId, int maxUsers, NanoClock clock, DeadlineTimer timer, long graceNanos,
            long interruptWaitNanos, HistorySettings history, NamedClients clients, int vuSampleLimit,
            SessionBindings sessions) {
        this.sessions = sessions;
        if (vuSampleLimit <= 0) {
            throw new IllegalArgumentException("Expected a positive virtual user sample limit");
        }

        this.vuSampleLimit = vuSampleLimit;
        this.runId = runId;
        this.maxUsers = maxUsers;
        this.history = history;
        this.clients = clients;
        slots = new VuAdmission(this, runId, maxUsers, clock);

        this.clock = clock;
        this.timer = timer;
        this.graceNanos = graceNanos;
        this.interruptWaitNanos = interruptWaitNanos;
    }

    public synchronized void configureOpen(OpenProfile profile, Duration startDelayThreshold) {
        open = new OpenMeasurements(profile, startDelayThreshold);
    }

    public synchronized void configureSchedules(List<ScenarioSchedule> schedules) {
        for (var entry : schedules) {
            scenarioMetrics.put(entry.scenarioId(),
                    new ScenarioMeasurements(entry, this, this::acceptingMeasurementEvents, open));
        }
    }

    public synchronized RevisionDecision reviseClosed(ClosedRevision command) {
        if (stopped || finished || window != RunOutcome.Window.PARTIAL) {
            return new RevisionDecision(Status.NOT_RUNNING, 0);
        }

        var scenario = scenarioMetrics.get(command.scenarioId());
        if (scenario == null) {
            return new RevisionDecision(Status.UNKNOWN_SCENARIO, 0);
        }
        if (scenario.closed == null) {
            return new RevisionDecision(Status.UNSUPPORTED_PROFILE, 0);
        }

        long now = NanoClock.elapsed(windowStart, clock.now());
        if (scenarioFailures.get(command.scenarioId()) != null || now >= scenario.schedule.duration().toNanos()) {
            return new RevisionDecision(Status.NOT_RUNNING, 0);
        }

        var decision = scenario.closed.accept(command, maxUsers, now);
        if (decision.status() == Status.ACCEPTED) {
            wakeDriver.run();
        }
        return decision;
    }

    synchronized int closedTarget(String id, long at) {
        if (scenarioFailures.get(id) != null) {
            return 0;
        }

        var row = scenarioMetrics.get(id);
        if (!stopped) {
            row.closed.advance(NanoClock.elapsed(windowStart, clock.now()));
        }
        return row.closed.at(at);
    }

    synchronized int closedAdmissionTarget(String id, long at) {
        return scenarioFailures.get(id) == null ? scenarioMetrics.get(id).closed.forAdmission(at) : 0;
    }

    synchronized long nextClosedChange(String id, long at) {
        return scenarioFailures.get(id) == null ? scenarioMetrics.get(id).closed.nextChange(at) : Long.MAX_VALUE;
    }

    synchronized void scheduledStarted(String id, long dueAt, long now) {
        var row = scenarioMetrics.get(id);
        row.started();
        if (row.arrivals != null) {
            row.arrivals.started(dueAt, NanoClock.elapsed(windowStart, now));
        }
    }

    synchronized void scheduledLate(String id, long first, long end) {
        var row = scenarioMetrics.get(id);
        long elapsed = NanoClock.elapsed(windowStart, clock.now());
        if (snapshot == null && !stopped && elapsed < row.schedule.duration().toNanos() && first < end) {
            row.arrivals.schedulerLate(first, end, elapsed);
        }
    }

    synchronized void scheduledCapacity(String id, long dueAt) {
        var row = scenarioMetrics.get(id);
        long elapsed = NanoClock.elapsed(windowStart, clock.now());
        if (snapshot == null && !stopped && elapsed < row.schedule.duration().toNanos()) {
            row.arrivals.handleCapacity(new Arrival(dueAt, row.schedule.duration().toNanos()), null, elapsed);
        }
    }

    synchronized void scheduledStartFailed(String id) {
        var row = scenarioMetrics.get(id);
        if (row.arrivals != null && snapshot == null && !stopped
                && NanoClock.elapsed(windowStart, clock.now()) < row.schedule.duration().toNanos()) {
            row.arrivals.failedStart();
        }
    }

    synchronized void openStarted(String id, long due, long actual, boolean queued) {
        var row = scenarioMetrics.get(id);
        if (row != null) {
            row.started();
        }

        if (queued) {
            open.removeArrival();
        }
        open.started(due, NanoClock.elapsed(windowStart, actual));
    }

    synchronized Arrival nextOpenArrival() {
        return open.nextArrival();
    }

    synchronized void openArrivalExpired(boolean queued) {
        if (openAdmissionAt(clock.now())) {
            if (queued) {
                open.expireArrival();
            } else {
                open.drop(DropReason.QUEUE_EXPIRED, 1);
            }
        }
    }

    synchronized void openSchedulerLate(long first, long end) {
        long now = clock.now();
        if (end > first && openAdmissionAt(now)) {
            open.schedulerLate(first, end, NanoClock.elapsed(windowStart, now));
        }
    }

    synchronized void openCapacityBlocked(Arrival arrival, ArrivalWait wait) {
        long now = clock.now();
        if (openAdmissionAt(now)) {
            open.handleCapacity(arrival, wait, NanoClock.elapsed(windowStart, now));
        }
    }

    synchronized void openStartFailed(boolean queued) {
        if (openAdmissionAt(clock.now())) {
            if (queued) {
                open.removeArrival();
            }
            open.failedStart();
        }
    }

    private boolean openAdmissionAt(long now) {
        return snapshot == null && !stopped && NanoClock.elapsed(now, profileEnd) > 0;
    }

    synchronized void iterationStarted(String id) {
        if (snapshot != null) {
            return;
        }

        var row = scenarioMetrics.get(id);
        if (row != null) {
            row.iterationsStarted++;
        }
        var arrivals = row == null ? open : row.arrivals;
        if (arrivals != null) {
            arrivals.iterationStarted();
        }
    }

    private long admissionElapsed(long boundary) {
        return window == RunOutcome.Window.NOT_STARTED
                ? -1
                : NanoClock.elapsed(windowStart, stopped ? stoppedAt : boundary);
    }

    private Optional<SchedulingSnapshot> scheduling(long boundary) {
        long elapsed = admissionElapsed(boundary);
        if (open != null) {
            open.finishWindow(elapsed);
            return Optional.of(open.snapshot(elapsed, stopped));
        }

        var rows = scenarioMetrics.values().stream().map(row -> row.arrivals).filter(java.util.Objects::nonNull)
                .toList();
        return rows.isEmpty() ? Optional.empty() : Optional.of(OpenMeasurements.aggregate(rows, elapsed, stopped));
    }

    private Map<String, ScenarioMetrics> scenarioMetrics(long boundary) {
        var results = new LinkedHashMap<String, ScenarioMetrics>();
        long elapsed = admissionElapsed(boundary);

        scenarioMetrics.forEach((id, row) -> results.put(id,
                row.snapshot(elapsed, NanoClock.elapsed(windowStart, boundary), stopped)));
        return results;
    }

    NamedClients prepareClients(VuControl control, ResourceScope resources) throws Exception {
        return sessions == null ? clients : sessions.prepare(control, resources);
    }

    public NamedClients clients() {
        return clients;
    }

    public PoolCancellation poolCancellation() {
        return poolCancellation;
    }

    public synchronized void poolBindings(PoolBindings bindings) {
        poolBindings = bindings;
    }

    public synchronized PoolBindings poolBindings() {
        return poolBindings;
    }

    public synchronized void sharedState(RunSharedState state) {
        sharedState = state;
    }

    public synchronized RunSharedState sharedState() {
        return sharedState;
    }

    public synchronized void installPools(NamedDataPools pools) {
        this.pools = pools;
    }

    public synchronized NamedDataPools pools() {
        return pools;
    }

    public ActionObserver actionObserver() {
        return measurements;
    }

    ActionObserver actionObserver(String id) {
        var row = scenarioMetrics.get(id);
        if (row == null) {
            return measurements;
        }
        return (kind, name) -> {
            synchronized (this) {
                var total = measurements.start(kind, name);
                var local = row.measurements.start(kind, name);
                return new ActionObserver.Measurement() {
                    public void attempt() {
                        synchronized (RunControl.this) {
                            total.attempt();
                            local.attempt();
                        }
                    }

                    public void finish(ActionObserver.Status status, String reason, long durationNanos) {
                        synchronized (RunControl.this) {
                            total.finish(status, reason, durationNanos);
                            local.finish(status, reason, durationNanos);
                        }
                    }
                };
            }
        };
    }

    public HistorySettings history() {
        return history;
    }

    public void attach(Consumer<RunOutcome> publisher) {
        this.publisher = publisher;
    }

    synchronized void wakeDriverOnStop(Runnable wakeup) {
        wakeDriver = wakeup;
    }

    synchronized int retireTo(int target) {
        return retireTo(null, target);
    }

    synchronized int retireTo(String scenario, int target) {
        int retained = 0;
        for (var entry : users.entrySet()) {
            if (!entry.getValue().retiring() && belongsTo(entry.getKey(), scenario)) {
                retained++;
            }
        }

        for (var entry : users.reversed().entrySet()) {
            if (retained <= target) {
                break;
            }
            if (working.contains(entry.getKey()) && belongsTo(entry.getKey(), scenario)
                    && !entry.getValue().retiring()) {
                entry.getValue().retire();
                var row = scenarioMetrics.get(scenarioByUser.get(entry.getKey()));
                if (row != null) {
                    row.retired++;
                }
                retained--;
            }
        }
        return retained;
    }

    private boolean belongsTo(long user, String scenario) {
        return scenario == null || scenario.equals(scenarioByUser.get(user));
    }

    public VuAdmission slots() {
        return slots;
    }

    public void register(long id, VuControl user) {
        register(id, null, user);
    }

    synchronized void register(long id, String scenario, VuControl user) {
        if (scenario != null) {
            scenarioByUser.put(id, scenario);
        }
        users.put(id, user);
        working.add(id);
    }

    public boolean openWindow() {
        return openWindow(null);
    }

    public synchronized boolean openWindow(Duration profileDuration) {
        if (stopped) {
            return false;
        }

        windowStart = clock.now();
        profileEnd = profileDuration == null ? null : windowStart + profileDuration.toNanos();
        window = RunOutcome.Window.PARTIAL;
        stage = RunOutcome.PendingStage.VIRTUAL_USERS;
        return true;
    }

    public synchronized long windowStart() {
        return windowStart;
    }

    public synchronized void discard(long id) {
        working.remove(id);
        scenarioByUser.remove(id);

        var user = users.remove(id);
        if (user != null) {
            user.discard();
        }
    }

    public synchronized void completeUserAdmission() {
        completeUserAdmission(clock.now());
    }

    private void completeUserAdmission(long now) {
        if (!admissionsComplete) {
            admissionsComplete = true;
            if (profileEnd != null) {
                admissionEnd = NanoClock.elapsed(profileEnd, now) >= 0 ? profileEnd : now;
            }
        }

        closeWindowIfDrained(now);
    }

    synchronized void workEnded(long id) {
        if (working.remove(id)) {
            long now = clock.now();
            lastWorkEnd = now;

            var row = scenarioMetrics.get(scenarioByUser.get(id));
            if (row != null) {
                row.lastWorkEnd = NanoClock.elapsed(windowStart, now);
            }
            closeWindowIfDrained(now);
        }
    }

    private void closeWindowIfDrained(long now) {
        if (admissionsComplete && working.isEmpty() && window == RunOutcome.Window.PARTIAL
                && snapshot == null && (resultAt == null || NanoClock.elapsed(resultAt, now) < 0)) {
            long end = lastWorkEnd == null ? now : lastWorkEnd;
            if (admissionEnd != null && (lastWorkEnd == null || NanoClock.elapsed(end, admissionEnd) > 0)) {
                end = admissionEnd;
            }
            closeWindow(end);
        }
    }

    private void closeWindow(long end) {
        windowEnd = end;
        window = RunOutcome.Window.COMPLETE;
        stage = RunOutcome.PendingStage.CLEANUP;
    }

    /** Prepare dependencies outside the state lock, retaining partial setup for cleanup. */
    public void openScenario(ScenarioScope scope) throws Exception {
        var id = scope.plan().id();
        var resources = scope.poolResources();
        var prepared = poolBindings().prepareScenario(id, pools(), resources);

        if (!stopped()) {
            scope.prepare(prepared, sharedState().prepareScenario(id, resources));
        }
    }

    public synchronized void prepareScenario(String scenario) {
        scenarioFailures.put(scenario, null);
    }

    public synchronized void failScenario(String scenario, Failure failure) {
        if (scenario != null && scenarioFailures.get(scenario) == null) {
            scenarioFailures.put(scenario, failure);
            var row = scenarioMetrics.get(scenario);
            if (row != null && row.closed != null) {
                retireTo(scenario, 0);
            }
        }
    }

    synchronized boolean scenarioFailed(String scenario) {
        return scenarioFailures.get(scenario) != null;
    }

    synchronized boolean scenarioIdle(String scenario) {
        return scenarioMetrics.get(scenario).occupied == 0;
    }

    public synchronized ScopeResult scenarioResult(String scenario, boolean ran) {
        var failure = scenarioFailures.get(scenario);
        var row = scenarioMetrics.get(scenario);
        if (!ran) {
            return new ScopeResult(failure);
        }

        if (row != null && stopped) {
            long stopOffset = NanoClock.elapsed(windowStart, stoppedAt);
            if (failure != null && !failure.equals(fatal) || stopOffset >= row.schedule.duration().toNanos()
                    && row.occupied == 0 && row.cancelledUsers == 0 && row.lastWorkEnd <= stopOffset) {
                return new ScopeResult(failure);
            }
        }
        return scopeResult(failure);
    }

    public synchronized void finishScenario(String scenario, ScopeResult result) {
        scenarioResults.put(scenario, result);
    }

    private Map<String, ScopeResult> scenarioSnapshot() {
        var results = new LinkedHashMap<String, ScopeResult>();
        scenarioFailures.forEach((id, failure) -> results.put(id,
                scenarioResults.getOrDefault(id, scenarioResult(id, window != RunOutcome.Window.NOT_STARTED))));
        return results;
    }

    public synchronized ScopeResult scopeResult(Failure failure) {
        if (fatal != null) {
            return new ScopeResult(ScopeResult.Status.ABORTED, fatal);
        }
        if (stopped) {
            return new ScopeResult(ScopeResult.Status.STOPPED, failure);
        }
        return new ScopeResult(failure);
    }

    public synchronized ScopeResult runScopeResult() {
        return scopeResult(primaryFailure());
    }

    public CleanupFailures runCleanup() {
        return new CleanupFailures(failure -> registerCleanup(failure, false));
    }

    CleanupFailures userCleanup() {
        return new CleanupFailures(failure -> registerCleanup(failure, true));
    }

    private synchronized void registerCleanup(Failure failure, boolean virtualUser) {
        freezeIfDue();
        if (virtualUser) {
            if (sampledVuCleanup.size() >= vuSampleLimit) {
                vuCleanupFailures++;
                return;
            }
            sampledVuCleanup.add(failure);
        }

        cleanupFailures.add(failure);
    }

    private Failure primaryFailure() {
        if (fatal != null) {
            return fatal;
        }
        return workFailure == null && !cleanupFailures.isEmpty() ? cleanupFailures.getFirst() : workFailure;
    }

    public synchronized void confirmExit(long id, VirtualUser<VuResult> user, VuResult result) {
        freezeIfDue();
        slots.release(id, user);

        var userState = users.remove(id);
        workEnded(id);
        var scenario = scenarioByUser.remove(id);
        var row = scenarioMetrics.get(scenario);
        if (row != null) {
            row.occupied--;
            if (userState.retiring()) {
                row.retired--;
            }
        }

        if (result != null) {
            if (row != null && result.status() == VuResult.Status.CANCELLED) {
                row.cancelledUsers++;
            }
            if (result.status() == VuResult.Status.FAILED) {
                failScenario(scenario, result.failure());
            }
            userExits.record(result.status() == VuResult.Status.COMPLETED,
                    result.status() == VuResult.Status.CANCELLED);
            if (confirmed.size() < vuSampleLimit) {
                var retained = result.cleanupFailures().stream().filter(sampledVuCleanup::contains).toList();
                confirmed.put(id, retained.size() == result.cleanupFailures().size()
                        ? result
                        : new VuResult(result.status(), result.failure(), result.iterations(), retained,
                                result.detail(), result.iterationCounts()));
            }
            // A cleanup-only failure uses the first registered cleanup diagnostic as its VU cause.
            if (workFailure == null && result.status() == VuResult.Status.FAILED
                    && (result.cleanupFailures().isEmpty()
                            || result.cleanupFailures().getFirst() != result.failure())) {
                workFailure = result.failure();
            }
        }
    }

    public synchronized void record(ActionResult<?> action, UnaryOperator<ActionResult<?>> summarize) {
        freezeIfDue();
        if (snapshot == null) {
            actionCounts.record(action.outcome().failure() == null, action.cancelled());

            if (actions.size() < history.actionSamples()) {
                actions.add(history.retainPayloads() ? action : summarize.apply(action));
            }
        }
    }

    synchronized void recordIteration(String id, IterationResult iteration, long dueAt) {
        freezeIfDue();
        if (snapshot == null) {
            iterationCounts.record(iteration);

            var row = scenarioMetrics.get(id);
            if (row != null) {
                row.iterations.record(iteration);
            }
            var arrivals = row == null ? open : row.arrivals;
            if (arrivals != null) {
                arrivals.iterationFinished(iteration, dueAt, NanoClock.elapsed(windowStart, clock.now()));
            }
        }
    }

    public synchronized void beginCleanup(Failure failure) {
        freezeIfDue();
        if (workFailure == null) {
            workFailure = failure;
        }
        if (window == RunOutcome.Window.PARTIAL) {
            closeWindow(clock.now());
        }

        stage = RunOutcome.PendingStage.CLEANUP;
    }

    public void abort(Failure failure, VuControl caller) {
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
        poolCancellation.stop();
    }

    public synchronized boolean admit(BooleanSupplier condition) {
        return !stopped && condition.getAsBoolean();
    }

    public synchronized boolean beginPreparation() {
        if (stopped) {
            return false;
        }
        preparing = Thread.currentThread();
        return true;
    }

    public void endPreparation() {
        InterruptDelivery signal;
        synchronized (this) {
            preparing = null;
            signal = preparationSignal;
            preparationSignal = null;
        }
        if (signal != null) {
            var failure = signal.await();
            if (failure != null) {
                interruptFailed(failure, false);
            }
        }
    }

    public synchronized void stop() {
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

        stoppedAt = clock.now();
        forceAt = stoppedAt + grace;
        resultAt = forceAt + interruptWaitNanos;
        if (profileEnd != null) {
            completeUserAdmission(stoppedAt);
        }
        wakeDriver.run();
    }

    public synchronized boolean forceDue() {
        return fatal != null || forceAt != null && NanoClock.elapsed(forceAt, clock.now()) >= 0;
    }

    private void scheduleSnapshot() {
        if (timer != null) {
            timer.schedule(resultAt, this::freezeIfDue);
        }
    }

    private HttpMetricsSnapshot httpSnapshot(long boundary) {
        long end = windowEnd == null ? boundary : windowEnd;
        var duration = window == RunOutcome.Window.NOT_STARTED
                ? Optional.<Duration>empty()
                : Optional.of(Duration.ofNanos(NanoClock.elapsed(windowStart, end)));
        return measurements.freeze(duration);
    }

    private boolean acceptingMeasurementEvents() {
        return window == RunOutcome.Window.PARTIAL
                && (resultAt == null || NanoClock.elapsed(resultAt, clock.now()) < 0);
    }

    private synchronized void freezeIfDue() {
        if (snapshot == null && !finished && resultAt != null && NanoClock.elapsed(resultAt, clock.now()) >= 0) {
            var status = fatal == null ? RunOutcome.Status.STOP_INCOMPLETE : RunOutcome.Status.ABORTED;
            publish(new RunOutcome(runId, status, window, primaryFailure(),
                    cleanupFailures, confirmed, actions, slots.activeIds(), stage,
                    actionCounts.snapshot(), iterationCounts.snapshot(), httpSnapshot(resultAt), vuHistory(),
                    scheduling(resultAt), scenarioSnapshot(), scenarioMetrics(resultAt), measurements.operations()));
        }
    }

    private VuHistory vuHistory() {
        return new VuHistory(userExits.snapshot(), userExits.total() - confirmed.size(), vuCleanupFailures);
    }

    private void publish(RunOutcome result) {
        snapshot = result;
        if (publisher != null) {
            Runnable publication = () -> {
                RunOutcome selected;
                synchronized (this) {
                    selected = snapshot;
                }
                publisher.accept(selected);
            };

            try {
                Thread.startVirtualThread(publication);
            } catch (RejectedExecutionException rejection) {
                RejectedSubmission.start(publication, rejection);
            }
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
        poolCancellation.stop();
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
        for (var signal : signals) {
            signal.submit(Thread::startVirtualThread);
        }
    }

    void interruptFailed(Throwable failure, boolean virtualUser) {
        registerCleanup(new Failure("INTERRUPT_DELIVERY_FAILED", Failure.Phase.RESOURCE_CLOSE, failure), virtualUser);
    }

    public synchronized boolean stopped() {
        return stopped;
    }

    public synchronized List<Failure> finish() {
        freezeIfDue();
        finished = true;

        pools = NamedDataPools.empty();
        poolBindings = null;
        sessions = null;
        sharedState = null;
        sampledVuCleanup.clear();

        if (snapshot == null) {
            var primary = primaryFailure();
            var status = fatal != null
                    ? RunOutcome.Status.ABORTED
                    : stopped
                            ? RunOutcome.Status.STOPPED
                            : primary == null ? RunOutcome.Status.COMPLETED : RunOutcome.Status.FAILED;
            long boundary = clock.now();
            publish(new RunOutcome(runId, status, window, primary,
                    cleanupFailures, confirmed, actions, List.of(), null,
                    actionCounts.snapshot(), iterationCounts.snapshot(), httpSnapshot(boundary), vuHistory(),
                    scheduling(boundary), scenarioSnapshot(), scenarioMetrics(boundary), measurements.operations()));
        }
        return List.copyOf(cleanupFailures);
    }
}
