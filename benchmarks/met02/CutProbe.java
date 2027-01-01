package io.blaster.core.run;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.core.internal.execution.ActionObserver.Status;
import io.blaster.core.internal.runtime.RunControl;
import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.OperationKey;
import io.blaster.core.run.result.RunOutcome;

/** Runs unchanged against each arm's runtime classpath. */
public final class CutProbe {
    private static final long WAIT_SECONDS = 5;

    private CutProbe() {
    }

    public static void main(String[] args) throws Exception {
        delayedWriter();
        partialCancellation();
        completedRun();
        System.out.println("CutProbe PASS");
    }

    private static void delayedWriter() throws Exception {
        var timer = new ManualTimer();
        var control = new RunControl(UUID.randomUUID(), 1, timer.clock, timer, 0, 10);
        var published = new CompletableFuture<RunOutcome>();
        control.attach(published::complete);

        check(control.openWindow(), "open window");

        var observer = control.actionObserver();
        var before = observer.start("http", "shared");
        var at = observer.start("http", "shared");
        var after = observer.start("memory", "shared");

        var ready = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var written = new CompletableFuture<Void>();

        Thread.startVirtualThread(() -> {
            try {
                ready.countDown();
                await(release);
                at.attempt();
                check(!at.finish(Status.ERROR, "TIMEOUT", 500), "at cut rejected");

                timer.advance(1);
                after.attempt();
                check(!after.finish(Status.CANCELLED, "RUN_STOP", 900), "after cut rejected");
                written.complete(null);
            } catch (Throwable failure) {
                written.completeExceptionally(failure);
            }
        });

        await(ready);
        control.stop();

        timer.advance(9);
        before.attempt();
        check(before.finish(Status.SUCCESS, null, 5_000), "before cut accepted");

        timer.advance(1);
        release.countDown();
        written.get(WAIT_SECONDS, TimeUnit.SECONDS);

        // Deliberately deliver the timer after the cut and after the late writer.
        timer.deliver();
        var snapshot = published.get(WAIT_SECONDS, TimeUnit.SECONDS);
        var row = snapshot.httpMetrics().actions().get("shared");

        check(row.started() == 2 && row.attempts() == 1 && row.successes() == 1
                && row.errors() == 0 && row.cancelled() == 0 && row.unfinished() == 1,
                "HTTP cut counts");

        check(row.latency().count() == 1, "HTTP latency count");

        var memory = snapshot.operations().get(new OperationKey("memory", "shared"));
        check(memory.started() == 1 && memory.completed() == 0 && memory.unfinished() == 1
                && memory.latency().count() == 0, "memory cut counts");

        check(snapshot.httpMetrics().windowDuration().equals(Optional.of(Duration.ofNanos(10))),
                "original cut duration");

        control.finish();
        check(published.get(WAIT_SECONDS, TimeUnit.SECONDS) == snapshot, "snapshot identity");
        check(snapshot.httpMetrics().actions().get("shared") == row, "snapshot row identity");

        timer.close();
    }

    private static void partialCancellation() throws Exception {
        var timer = new ManualTimer();
        var entered = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closed = new AtomicInteger();
        var resources = new ResourceScope();
        resources.register(closed::incrementAndGet);

        var scenario = new ScenarioPlan("orders",
                context -> Action.measuredProtocolAction("memory", "hold", (user, invocation) -> {
                    entered.countDown();
                    holdUntilReleased(release, interrupted);
                    return ActionOutcome.success("late");
                }));
        var runner = new Runner(timer.clock, Thread.ofVirtual().factory(), time -> timer);
        var schedule = ScenarioSchedule.closed("orders", new ClosedProfile(1, 1, Duration.ofHours(1)));
        var scheduled = RunPlan.scheduled(List.of(scenario), List.of(schedule), 1);
        var plan = new RunPlan(scheduled.scenarios(), settings(), scheduled.lifecycle(), null, null, null, null,
                scheduled.schedules());
        var handle = runner.start(plan, resources);

        RunOutcome snapshot;
        try {
            if (!entered.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new AssertionError("entry timeout: " + handle.outcome().toCompletableFuture().getNow(null));
            }
            handle.stop();
            timer.deliver();
            await(interrupted);

            timer.advance(10);
            timer.deliver();
            snapshot = handle.outcome().toCompletableFuture().get(WAIT_SECONDS, TimeUnit.SECONDS);

            check(snapshot.status() == RunOutcome.Status.STOP_INCOMPLETE
                    && snapshot.window() == RunOutcome.Window.PARTIAL
                    && snapshot.pendingStage() == RunOutcome.PendingStage.VIRTUAL_USERS
                    && snapshot.pendingUsers().equals(List.of(1L)), "partial state");

            var key = new OperationKey("memory", "hold");
            var row = snapshot.operations().get(key);
            var local = snapshot.scenarioMetrics().get("orders").operations().get(key);

            check(row.started() == 1 && row.unfinished() == 1 && row.latency().count() == 0,
                    "partial global counts");

            check(row.equals(local), "partial scenario counts");

            check(!handle.cleanup().toCompletableFuture().isDone() && closed.get() == 0,
                    "resource remains owned");
        } finally {
            release.countDown();
        }

        handle.cleanup().toCompletableFuture().get(WAIT_SECONDS, TimeUnit.SECONDS);
        check(closed.get() == 1, "resource closed once");

        check(handle.outcome().toCompletableFuture().get(WAIT_SECONDS, TimeUnit.SECONDS) == snapshot,
                "partial remains published");

        check(snapshot.operations().get(new OperationKey("memory", "hold")).unfinished() == 1,
                "late completion cannot mutate partial");
    }

    private static void completedRun() throws Exception {
        var timer = new ManualTimer();
        var scenario = new ScenarioPlan("orders",
                context -> Action.measuredProtocolAction("http", "shared", (user, invocation) -> {
                    invocation.attempt().run();
                    timer.advance(5_000);
                    return ActionOutcome.success("ok");
                }));
        var runner = new Runner(timer.clock, Thread.ofVirtual().factory(), time -> timer);
        var handle = runner.start(new RunPlan(List.of(scenario), settings()));
        var snapshot = handle.outcome().toCompletableFuture().get(WAIT_SECONDS, TimeUnit.SECONDS);
        handle.cleanup().toCompletableFuture().get(WAIT_SECONDS, TimeUnit.SECONDS);

        check(snapshot.status() == RunOutcome.Status.COMPLETED
                && snapshot.window() == RunOutcome.Window.COMPLETE, "full state");

        var row = snapshot.httpMetrics().actions().get("shared");

        check(row.started() == 1 && row.attempts() == 1 && row.successes() == 1
                && row.unfinished() == 0 && row.latency().count() == 1, "full HTTP counts");

        check(handle.outcome().toCompletableFuture().get(WAIT_SECONDS, TimeUnit.SECONDS) == snapshot,
                "full snapshot identity");
    }

    private static RunSettings settings() {
        return new RunSettings("orders", 1, 1, IterationPolicy.ONCE, null, Duration.ZERO, Duration.ofNanos(10));
    }

    private static void holdUntilReleased(CountDownLatch release, CountDownLatch interrupted) {
        while (true) {
            try {
                check(release.await(WAIT_SECONDS, TimeUnit.SECONDS), "release timeout");
                return;
            } catch (InterruptedException stopped) {
                interrupted.countDown();
            }
        }
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        check(latch.await(WAIT_SECONDS, TimeUnit.SECONDS), "latch timeout");
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class ManualTimer implements DeadlineTimer {
        private final List<Task> tasks = new ArrayList<>();
        private volatile long now;
        private boolean closed;
        private final NanoClock clock = new NanoClock(() -> now);

        synchronized void advance(long nanos) {
            now += nanos;
        }

        @Override
        public synchronized Ticket schedule(long deadline, Runnable callback) {
            check(!closed, "timer closed");
            var task = new Task(deadline, callback);
            tasks.add(task);
            return () -> cancel(task);
        }

        private synchronized boolean cancel(Task task) {
            return tasks.remove(task);
        }

        private synchronized Task next() {
            for (var task : tasks) {
                if (task.deadline <= now) {
                    tasks.remove(task);
                    return task;
                }
            }
            return null;
        }

        void deliver() {
            Task task;
            while ((task = next()) != null) {
                task.callback.run();
            }
        }

        @Override
        public synchronized void close() {
            closed = true;
            tasks.clear();
        }

        private record Task(long deadline, Runnable callback) {
        }
    }
}
