package io.blaster.core;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ThreadFactory;
import java.util.function.Function;

import io.blaster.api.Failure;

import static io.blaster.api.Failure.Phase.BODY;
import static io.blaster.api.Failure.Phase.SETUP;
import static io.blaster.api.Failure.Phase.START_VU;

public final class Runner {
    private static final Duration JOIN_POLL = Duration.ofMillis(1);
    private final NanoClock clock;
    private final ThreadFactory coordinators;
    private final Function<NanoClock, DeadlineTimer> timers;

    public Runner() {
        this(NanoClock.system());
    }

    Runner(NanoClock clock) {
        this(clock, Thread.ofVirtual().name("blaster-run-", 1).factory());
    }

    Runner(NanoClock clock, ThreadFactory coordinators) {
        this(clock, coordinators, ScheduledDeadlineTimer::new);
    }

    Runner(NanoClock clock, ThreadFactory coordinators, Function<NanoClock, DeadlineTimer> timers) {
        this.clock = clock;
        this.coordinators = coordinators;
        this.timers = timers;
    }

    public RunHandle start(RunPlan plan) {
        return start(plan, new ResourceScope());
    }

    public RunHandle start(RunPlan plan, ResourceScope externalResources) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(externalResources, "externalResources");
        var runId = UUID.randomUUID();
        var timer = timers.apply(clock);
        var settings = plan.settings();
        var control = new RunControl(runId, settings.maxActiveUsers(), clock, timer,
                settings.stopGracePeriod().toNanos(), settings.stopInterruptWait().toNanos());
        var handle = new RunHandle(control::stop);
        try {
            coordinators.newThread(() -> coordinate(runId, plan, externalResources, handle, control, timer)).start();
        } catch (RuntimeException | Error failure) {
            timer.close();
            throw failure;
        }
        return handle;
    }

    private void coordinate(UUID runId, RunPlan plan, ResourceScope externalResources, RunHandle handle,
                            RunControl control, DeadlineTimer timer) {
        var resources = new ResourceScope();
        var scope = new LifecycleScope<>(new ScopeContext(runId, null, resources), plan.lifecycle(), resources);
        var scopes = new ArrayList<ScenarioScope>();
        var cleanup = new CleanupFailures();
        Map<Long, VuResult> users = new LinkedHashMap<>();
        RunOutcome.Window window = RunOutcome.Window.NOT_STARTED;
        Failure failure = null;
        try {
            try {
                if (control.beginPreparation()) {
                    scope.prepare();
                }
                for (var scenario : plan.scenarios()) {
                    if (!control.beginPreparation()) {
                        break;
                    }
                    var scenarioScope = new ScenarioScope(runId, scenario);
                    scopes.add(scenarioScope);
                    scenarioScope.prepare();
                }
            } finally {
                control.endPreparation();
            }
            if (control.admit()) {
                failure = runUsers(plan, users, control, timer);
                window = RunOutcome.Window.COMPLETE;
            }
        } catch (Throwable cause) {
            var reason = cause instanceof InterruptedException && control.forceDue()
                    ? "RUN_STOP" : ActionExecutor.exceptionReason(cause);
            failure = new Failure(reason, SETUP, cause);
            if (cause instanceof Error && !(cause instanceof AssertionError)) {
                control.abort(failure, null);
            }
        } finally {
            Thread.interrupted();
            java.util.function.Consumer<Error> onFatal = error -> control.abort(
                    new Failure(ActionExecutor.exceptionReason(error), cleanup.all().getLast().phase(), error), null);
            for (var scenario : scopes.reversed()) {
                scenario.close(new ScopeResult(cleanup.primary(failure)), cleanup, onFatal);
            }
            scope.close(new ScopeResult(cleanup.primary(failure)), cleanup, onFatal);
            externalResources.close(cleanup, onFatal);
        }
        var fatal = control.fatal();
        var primary = fatal == null ? cleanup.primary(failure) : fatal;
        control.finish();
        timer.close();
        var status = fatal != null ? RunOutcome.Status.ABORTED : control.stopped() ? RunOutcome.Status.STOPPED
                : primary == null ? RunOutcome.Status.COMPLETED : RunOutcome.Status.FAILED;
        handle.finish(new RunOutcome(runId, status, window, primary, cleanup.all(), users, control.actions()));
    }

    private Failure runUsers(RunPlan plan, Map<Long, VuResult> results, RunControl control, DeadlineTimer timer) {
        var settings = plan.settings();
        var scenario = plan.selectedScenario();
        var slots = control.slots();
        Map<Long, VirtualUser<VuResult>> active = new LinkedHashMap<>();
        long startedAt = clock.now();
        Failure failure = null;
        for (int i = 0; i < settings.users(); i++) {
            var launch = slots.launch(scenario.id(), (user, reservedAt) -> {
                var state = new VuControl(control, clock, reservedAt, settings.vuTimeout());
                control.register(user.vuId(), state);
                var actions = new ActionExecutor(clock, state, control::record);
                var work = new VuWork(new IterationExecutor(actions), scenario.scenario(), user, scenario.users(),
                        settings.iterations(), clock, startedAt, control, state);
                var vu = new VirtualUser<>(user, work::run);
                state.arm(vu.thread(), timer);
                return vu;
            });
            if (launch.status() == VuAdmission.Status.ADMISSION_CLOSED) {
                break;
            }
            if (launch.status() != VuAdmission.Status.STARTED) {
                failure = new Failure(launch.status().name(), START_VU, launch.cause());
                break;
            }
            active.put(launch.id(), launch.user());
        }

        boolean interrupted = false;
        while (!active.isEmpty()) {
            var entries = active.entrySet().iterator();
            while (entries.hasNext()) {
                var entry = entries.next();
                try {
                    if (!slots.confirmExit(entry.getKey(), JOIN_POLL)) {
                        continue;
                    }
                } catch (InterruptedException ignored) {
                    interrupted = true;
                    continue;
                }
                entries.remove();
                control.unregister(entry.getKey());
                try {
                    var outcome = entry.getValue().outcome().toCompletableFuture().join();
                    results.put(entry.getKey(), outcome);
                    if (failure == null && outcome.status() == VuResult.Status.FAILED) {
                        failure = outcome.failure();
                    }
                } catch (CompletionException exception) {
                    if (failure == null) {
                        failure = new Failure(ActionExecutor.exceptionReason(exception.getCause()),
                                BODY, exception.getCause());
                    }
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return failure;
    }
}
