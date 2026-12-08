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
        Failure failure = null;
        for (int i = 0; i < settings.users(); i++) {
            boolean last = i + 1 == settings.users();
            var launch = slots.launch(scenario.id(), () -> window == null || window.contains(clock.now()), (user, reservedAt) -> {
                var state = new VuControl(control, clock, reservedAt, settings.vuTimeout());
                control.register(user.vuId(), state);
                var actions = new ActionExecutor(clock, state.lock(), state::currentCancellation,
                        result -> control.record(result.inScenario(user.scenarioId()), ActionResult::summary),
                        control.actionObserver());
                var work = new VuWork(new IterationExecutor(actions), scenario.scenario(), user, scenario.users(),
                        settings.iterations(), clock, startedAt, control, state);
                var vu = new VirtualUser<>(user, work::run, () -> readyToJoin.add(user.vuId()));
                state.arm(vu.thread(), timer);
                if (last) {
                    control.completeUserAdmission();
                }
                return vu;
            });
            if (launch.status() != VuAdmission.Status.STARTED) {
                control.discard(launch.id());
                if (launch.status() != VuAdmission.Status.ADMISSION_CLOSED) {
                    failure = new Failure(launch.status().name(), START_VU, launch.cause());
                    if (launch.cause() instanceof Error error && !(error instanceof AssertionError)) {
                        control.abort(failure, null);
                    }
                }
                break;
            }
            active.put(launch.id(), launch.user());
        }

        control.completeUserAdmission();

        boolean interrupted = false;
        while (!active.isEmpty()) {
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
                if (failure == null && outcome.status() == VuResult.Status.FAILED) {
                    failure = outcome.failure();
                }
            } catch (CompletionException exception) {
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
