package io.blaster.core.internal.runtime;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.BooleanSupplier;

import io.blaster.api.failure.Failure;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.IterationExecutor;
import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.RunPlan;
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
    private final LinkedHashMap<Long, VirtualUser<VuResult>> active = new LinkedHashMap<>();
    private final LinkedBlockingQueue<Long> notifications = new LinkedBlockingQueue<>();
    private Failure failure;
    private boolean interrupted;

    public UserDrive(NanoClock clock, RunPlan plan, RunControl control, DeadlineTimer timer) {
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
            if (settings.scheduledClosed()) {
                var curve = plan.closedProfile() == null
                        ? new ClosedProfile(settings.users(), settings.users(), settings.iterations().window())
                        : plan.closedProfile();
                runClosed(curve);
            } else {
                for (int i = 0; i < settings.users(); i++) {
                    if (launch(() -> true, i + 1 == settings.users()) != VuAdmission.Status.STARTED) {
                        break;
                    }
                }
            }

            control.completeUserAdmission();
            while (!active.isEmpty()) {
                awaitNotification();
            }
            return failure;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void runClosed(ClosedProfile profile) {
        long end = profile.duration().toNanos();
        timer.schedule(origin + end, control::completeUserAdmission);
        while (!control.stopped() && failure == null) {
            long now = elapsed();
            if (now >= end) {
                return;
            }
            int target = profile.targetAt(now);
            int retained = control.retireTo(target);
            boolean resample = false;
            while (retained < target && active.size() < plan.settings().maxActiveUsers()) {
                int occupied = retained;
                var status = launch(() -> elapsed() < end && occupied < profile.targetAt(elapsed()), false);
                if (status != VuAdmission.Status.STARTED) {
                    if (status == VuAdmission.Status.ADMISSION_CLOSED) {
                        resample = true;
                        break;
                    }
                    return;
                }
                retained++;
            }
            if (resample) {
                continue;
            }
            var completed = awaitAt(profile.nextChangeAfter(now));
            if (completed != null && completed.status() == VuResult.Status.CANCELLED) {
                return;
            }
        }
    }

    private long elapsed() {
        return NanoClock.elapsed(origin, clock.now());
    }

    private VuResult awaitAt(long offset) {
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
        var settings = plan.settings();
        var scenario = plan.selectedScenario();
        var launch = control.slots().launch(scenario.id(), eligible, (user, reservedAt) -> {
            var state = new VuControl(control, clock, reservedAt, settings.vuTimeout());
            control.register(user.vuId(), state);
            var actions = new ActionExecutor(clock, state.lock(), state::currentCancellation,
                    result -> control.record(result.inScenario(user.scenarioId()), ActionResult::summary),
                    control.actionObserver());
            var work = new VuWork(new IterationExecutor(actions), scenario.scenario(), user, scenario.users(),
                    settings.iterations(), clock, origin, control, state);
            var vu = new VirtualUser<>(user, work::run, () -> notifications.offer(user.vuId()));
            state.arm(vu.thread(), timer);
            if (lastFixed) {
                control.completeUserAdmission();
            }
            return vu;
        });
        if (launch.status() == VuAdmission.Status.STARTED) {
            active.put(launch.id(), launch.user());
        } else {
            control.discard(launch.id());
            if (launch.status() != VuAdmission.Status.ADMISSION_CLOSED && failure == null) {
                failure = new Failure(launch.status().name(), START_VU, launch.cause());
                if (launch.cause() instanceof Error error && !(error instanceof AssertionError)) {
                    control.abort(failure, null);
                }
            }
        }
        return launch.status();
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
            outcome = new VuResult(VuResult.Status.FAILED, new Failure(ActionExecutor.exceptionReason(cause), BODY, cause),
                    List.of(), List.of(), null);
        }
        control.confirmExit(id, user, outcome);
        if (failure == null && outcome.status() == VuResult.Status.FAILED) {
            failure = outcome.failure();
        }
        return outcome;
    }
}
