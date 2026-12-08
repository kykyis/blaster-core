package io.blaster.core.internal.runtime;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import io.blaster.api.failure.Failure;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.IterationExecutor;
import io.blaster.core.internal.scheduling.ScheduleWindow;
import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.result.ActionResult;
import io.blaster.core.run.result.VuResult;
import static io.blaster.api.failure.Failure.Phase.BODY;
import static io.blaster.api.failure.Failure.Phase.START_VU;

/** Owns the coordinator's launch, notification and join loop. */
public final class UserDrive {
    private final NanoClock clock;

    public UserDrive(NanoClock clock) {
        this.clock = clock;
    }

    public Failure run(RunPlan plan, RunControl control, DeadlineTimer timer) {
        var settings = plan.settings();
        var scenario = plan.selectedScenario();
        var slots = control.slots();
        Map<Long, VirtualUser<VuResult>> active = new LinkedHashMap<>();
        var readyToJoin = new LinkedBlockingQueue<Long>();
        long startedAt = control.windowStart();
        var window = settings.scheduledClosed() ? new ScheduleWindow(startedAt, settings.iterations().window()) : null;
        if (window != null) {
            timer.schedule(window.start() + window.durationNanos(), control::completeUserAdmission);
        }
        Failure failure = null;
        boolean admitting = true;
        boolean interrupted = false;
        int launched = 0;
        while (true) {
            while (admitting && active.size() < settings.users()
                    && (window == null ? launched < settings.users() : window.contains(clock.now()))) {
                boolean lastFixed = window == null && launched + 1 == settings.users();
                var launch = slots.launch(scenario.id(), () -> window == null || window.contains(clock.now()),
                        (user, reservedAt) -> {
                            var state = new VuControl(control, clock, reservedAt, settings.vuTimeout());
                            control.register(user.vuId(), state);
                            var actions = new ActionExecutor(clock, state.lock(), state::currentCancellation,
                                    result -> control.record(result.inScenario(user.scenarioId()), ActionResult::summary),
                                    control.actionObserver());
                            var work = new VuWork(new IterationExecutor(actions), scenario.scenario(), user, scenario.users(),
                                    settings.iterations(), clock, startedAt, control, state);
                            var vu = new VirtualUser<>(user, work::run, () -> readyToJoin.add(user.vuId()));
                            state.arm(vu.thread(), timer);
                            if (lastFixed) {
                                control.completeUserAdmission();
                            }
                            return vu;
                        });
                if (launch.status() != VuAdmission.Status.STARTED) {
                    admitting = false;
                    control.discard(launch.id());
                    if (launch.status() != VuAdmission.Status.ADMISSION_CLOSED) {
                        failure = new Failure(launch.status().name(), START_VU, launch.cause());
                        if (launch.cause() instanceof Error error && !(error instanceof AssertionError)) {
                            control.abort(failure, null);
                        }
                    }
                    break;
                }
                launched++;
                active.put(launch.id(), launch.user());
            }
            if (window == null || !admitting || !window.contains(clock.now()) || control.stopped()) {
                admitting = false;
                control.completeUserAdmission();
            }
            if (active.isEmpty()) {
                break;
            }
            long id;
            try {
                id = readyToJoin.take();
            } catch (InterruptedException ignored) {
                interrupted = true;
                continue;
            }

            var user = active.get(id);
            try {
                user.join();
            } catch (InterruptedException ignored) {
                interrupted = true;
                readyToJoin.add(id);
                continue;
            }
            active.remove(id);
            VuResult outcome = null;
            try {
                outcome = user.outcome().toCompletableFuture().join();
                if (outcome.status() == VuResult.Status.FAILED) {
                    if (failure == null) {
                        failure = outcome.failure();
                    }
                    if (window != null) {
                        admitting = false;
                    }
                } else if (outcome.status() == VuResult.Status.CANCELLED && window != null) {
                    admitting = false;
                }
            } catch (CompletionException exception) {
                if (window != null) {
                    admitting = false;
                }
                if (failure == null) {
                    failure = new Failure(ActionExecutor.exceptionReason(exception.getCause()),
                            BODY, exception.getCause());
                }
            } finally {
                control.confirmExit(id, user, outcome);
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return failure;
    }
}
