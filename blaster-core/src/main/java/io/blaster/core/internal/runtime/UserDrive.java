package io.blaster.core.internal.runtime;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import io.blaster.api.context.UserContext;
import io.blaster.api.failure.Failure;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.IterationExecutor;
import io.blaster.core.internal.runtime.OpenMeasurements.Arrival;
import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.plan.ArrivalWait;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.OpenProfile;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.ActionResult;
import io.blaster.core.run.result.VuResult;

import static io.blaster.api.failure.Failure.Phase.BODY;
import static io.blaster.api.failure.Failure.Phase.START_VU;

/** Owns the coordinator's launch, notification and join loop. */
public final class UserDrive {
    private static final long WAKE = 0;

    private final NanoClock clock;
    private final RunPlan plan;
    private final RunControl control;
    private final DeadlineTimer timer;
    private final long origin;
    private final Consumer<String> completedScenario;
    private final LinkedHashMap<Long, VirtualUser<VuResult>> active = new LinkedHashMap<>();
    private final LinkedBlockingQueue<Long> notifications = new LinkedBlockingQueue<>();
    private Failure failure;
    private boolean interrupted;

    public UserDrive(NanoClock clock, RunPlan plan, RunControl control, DeadlineTimer timer) {
        this(clock, plan, control, timer, scenario -> {
        });
    }

    public UserDrive(NanoClock clock, RunPlan plan, RunControl control, DeadlineTimer timer,
            Consumer<String> completedScenario) {
        this.completedScenario = completedScenario;
        this.clock = clock;
        this.plan = plan;
        this.control = control;
        this.timer = timer;
        origin = control.windowStart();
    }

    public Failure run() {
        control.wakeDriverOnStop(() -> notifications.offer(WAKE));
        try {
            var settings = plan.settings();
            ScheduledDrive scheduled = null;
            if (!plan.schedules().isEmpty()) {
                long end = plan.profileDuration().toNanos();
                timer.schedule(origin + end, control::completeUserAdmission);
                scheduled = new ScheduledDrive(this, control, plan.schedules());
                scheduled.run(end);
            } else if (plan.openProfile() != null) {
                runOpen(plan.openProfile());
            } else if (settings.scheduledClosed()) {
                var curve = plan.closedProfile() == null
                        ? new ClosedProfile(settings.users(), settings.users(), settings.iterations().window())
                        : plan.closedProfile();
                runClosed(curve);
            } else {
                launchFixedUsers(settings.users());
            }

            control.completeUserAdmission();

            while (!active.isEmpty()) {
                if (scheduled != null && !control.stopped()) {
                    scheduled.finishIdleScenarios();
                }
                awaitNotification();
            }
            return failure;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void launchFixedUsers(int count) {
        for (int i = 0; i < count; i++) {
            if (launch(() -> true, i + 1 == count) != VuAdmission.Status.STARTED) {
                break;
            }
        }
    }

    private void runClosed(ClosedProfile profile) {
        long end = profile.duration().toNanos();
        var scenario = plan.settings().scenarioId();
        timer.schedule(origin + end, control::completeUserAdmission);

        while (!control.stopped() && failure == null && !control.scenarioFailed(scenario)) {
            long now = elapsed();
            if (now >= end) {
                return;
            }

            var admission = fillClosed(scenario, now, end);
            if (admission == VuAdmission.Status.ADMISSION_CLOSED) {
                continue;
            }
            if (admission != VuAdmission.Status.STARTED) {
                return;
            }

            var completed = awaitAt(control.nextClosedChange(scenario, now));
            if (completed != null && completed.status() == VuResult.Status.CANCELLED) {
                return;
            }
        }
    }

    private VuAdmission.Status fillClosed(String scenario, long now, long end) {
        int target = control.closedTarget(scenario, now);
        int retained = control.retireTo(target);

        while (retained < target && active.size() < plan.settings().maxActiveUsers()) {
            int occupied = retained;
            var status = launch(
                    () -> elapsed() < end && occupied < control.closedAdmissionTarget(scenario, elapsed()), false);
            if (status != VuAdmission.Status.STARTED) {
                return status;
            }
            retained++;
        }

        return VuAdmission.Status.STARTED;
    }

    private void runOpen(OpenProfile profile) {
        long cursor = 0;
        long end = profile.duration().toNanos();
        var wait = plan.arrivalWait();
        timer.schedule(origin + end, control::completeUserAdmission);

        while (!control.stopped() && elapsed() < end) {
            drainArrivals(end);
            long now = elapsed();
            long dueCount = profile.dueBy(now);
            if (now >= end) {
                break;
            }

            if (cursor >= dueCount) {
                long wakeAt = cursor < profile.total() ? profile.offsetOf(cursor) : end;
                var pending = control.nextOpenArrival();
                if (pending != null) {
                    wakeAt = Math.min(wakeAt, pending.expiresAt());
                }
                awaitAt(wakeAt);
                continue;
            }

            long newest = dueCount - 1;
            control.openSchedulerLate(cursor, newest);
            cursor = newest;

            var arrival = arrival(profile, cursor, end, wait);
            var status = control.nextOpenArrival() == null
                    ? launchArrival(arrival, false, () -> profile.dueBy(elapsed()) == dueCount)
                    : VuAdmission.Status.AT_CAPACITY;
            boolean retry = handleOpenAdmission(status, profile, dueCount, end, arrival, wait);
            if (retry) {
                continue;
            }
            cursor++;
        }
    }

    private boolean handleOpenAdmission(VuAdmission.Status status, OpenProfile profile, long dueCount, long end,
            Arrival arrival, ArrivalWait wait) {
        if (status == VuAdmission.Status.ADMISSION_CLOSED) {
            if (control.stopped() || elapsed() >= end || profile.dueBy(elapsed()) > dueCount) {
                return true;
            }
            control.openArrivalExpired(false);
        } else if (status == VuAdmission.Status.AT_CAPACITY) {
            control.openCapacityBlocked(arrival, wait);
        }
        return false;
    }

    private static Arrival arrival(OpenProfile profile, long cursor, long end, ArrivalWait wait) {
        long offset = profile.offsetOf(cursor);
        return new Arrival(offset, wait == null ? end : offset + Math.min(end - offset, wait.maxAge().toNanos()));
    }

    private void drainArrivals(long end) {
        while (!control.stopped() && elapsed() < end) {
            var next = control.nextOpenArrival();
            if (next == null) {
                return;
            }
            if (elapsed() >= next.expiresAt()) {
                control.openArrivalExpired(true);
                continue;
            }
            if (launchArrival(next, true, () -> true) == VuAdmission.Status.AT_CAPACITY) {
                return;
            }
        }
    }

    private VuAdmission.Status launchArrival(Arrival arrival, boolean queued, BooleanSupplier current) {
        return launch(() -> elapsed() < arrival.expiresAt() && current.getAsBoolean(), false, arrival.dueAt(), queued);
    }

    void finishScenario(String scenario) {
        completedScenario.accept(scenario);
    }

    long elapsed() {
        return NanoClock.elapsed(origin, clock.now());
    }

    VuResult awaitAt(long offset) {
        if (elapsed() >= offset) {
            return null;
        }

        var wakeup = timer.schedule(origin + offset, () -> notifications.offer(WAKE));
        try {
            return awaitNotification();
        } finally {
            wakeup.cancel();
        }
    }

    private VuAdmission.Status launch(BooleanSupplier eligible, boolean lastFixed) {
        return launch(eligible, lastFixed, -1, false);
    }

    private VuAdmission.Status launch(BooleanSupplier eligible, boolean lastFixed, long dueAt, boolean queued) {
        return launch(plan.selectedScenario(), plan.settings().iterations(), eligible, lastFixed, dueAt, queued);
    }

    VuAdmission.Status launchScheduled(ScenarioSchedule schedule, long dueAt, BooleanSupplier eligible) {
        var policy = new IterationPolicy(schedule.open() == null ? Long.MAX_VALUE : 1, schedule.duration());
        return launch(plan.scenario(schedule.scenarioId()), policy, eligible, false, dueAt, false);
    }

    private VuAdmission.Status launch(ScenarioPlan scenario, IterationPolicy policy, BooleanSupplier eligible,
            boolean lastFixed, long dueAt, boolean queued) {
        var launch = control.slots().launch(scenario.id(), eligible,
                (user, reservedAt) -> prepareUser(scenario, policy, lastFixed, dueAt, user, reservedAt),
                startedAt -> recordStart(scenario.id(), dueAt, queued, startedAt),
                () -> recordStartFailure(scenario.id(), dueAt, queued));

        if (launch.status() == VuAdmission.Status.STARTED) {
            active.put(launch.id(), launch.user());
        } else {
            control.discard(launch.id());

            if (launch.status() == VuAdmission.Status.START_FAILED
                    && (plan.openProfile() == null || launch.cause() instanceof Error)) {
                var cause = new Failure(launch.status().name(), START_VU, launch.cause());
                control.failScenario(scenario.id(), cause);
                if (failure == null) {
                    failure = cause;
                }
                if (launch.cause() instanceof Error error && !(error instanceof AssertionError)) {
                    control.abort(cause, null);
                }
            }
        }
        return launch.status();
    }

    private VirtualUser<VuResult> prepareUser(ScenarioPlan scenario, IterationPolicy policy, boolean lastFixed,
            long dueAt, UserContext user, long reservedAt) {
        var state = new VuControl(control, clock, reservedAt, plan.settings().vuTimeout());
        control.register(user.vuId(), user.scenarioId(), state);

        var actions = new ActionExecutor(clock, state.lock(), state::currentCancellation,
                result -> control.record(result.inScenario(user.scenarioId()), ActionResult::summary),
                control.actionObserver(scenario.id()));
        var work = new VuWork(new IterationExecutor(actions), scenario.scenario(), user, scenario.users(),
                policy, clock, origin, control, state, dueAt);
        var vu = new VirtualUser<>(user, work::run, () -> notifications.offer(user.vuId()));

        state.arm(vu.thread(), timer);
        if (lastFixed) {
            control.completeUserAdmission();
        }
        return vu;
    }

    private void recordStart(String scenario, long dueAt, boolean queued, long startedAt) {
        if (!plan.schedules().isEmpty()) {
            control.scheduledStarted(scenario, dueAt, startedAt);
        } else if (dueAt >= 0) {
            control.openStarted(scenario, dueAt, startedAt, queued);
        } else if (plan.settings().scheduledClosed()) {
            control.scheduledStarted(scenario, -1, startedAt);
        }
    }

    private void recordStartFailure(String scenario, long dueAt, boolean queued) {
        if (!plan.schedules().isEmpty()) {
            control.scheduledStartFailed(scenario);
        } else if (dueAt >= 0) {
            control.openStartFailed(queued);
        }
    }

    private VuResult awaitNotification() {
        long id;
        try {
            id = notifications.take();
        } catch (InterruptedException ignored) {
            interrupted = true;
            return null;
        }
        if (id == WAKE) {
            return null;
        }

        var user = active.get(id);
        try {
            user.join();
        } catch (InterruptedException ignored) {
            interrupted = true;
            notifications.offer(id);
            return null;
        }

        active.remove(id);

        VuResult outcome;
        try {
            outcome = user.outcome().toCompletableFuture().join();
        } catch (CompletionException exception) {
            var cause = exception.getCause();
            outcome = new VuResult(VuResult.Status.FAILED,
                    new Failure(ActionExecutor.exceptionReason(cause), BODY, cause),
                    List.of(), List.of(), null);
        }

        control.confirmExit(id, user, outcome);
        return outcome;
    }
}
