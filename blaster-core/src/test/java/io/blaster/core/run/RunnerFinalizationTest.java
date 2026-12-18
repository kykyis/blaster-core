package io.blaster.core.run;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.core.internal.ThreadStartFailures;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class RunnerFinalizationTest {
    @Test
    void publishesTheFinalizationFailureToBothStagesAfterClosingResources() throws Exception {
        var fault = new LinkageError("Snapshot failure");
        var failClock = new AtomicBoolean();
        var closed = new AtomicBoolean();
        var resources = new ResourceScope();
        resources.register(() -> closed.set(true));
        var clock = new NanoClock(() -> {
            if (failClock.get()) {
                throw fault;
            }
            return 0;
        });
        var lifecycle = new Lifecycle<ScopeContext, ScopeResult>(context -> {
        },
                (context, result) -> failClock.set(true));
        var scenario = new ScenarioPlan("work", user -> action("pass", context -> true));
        var plan = new RunPlan(List.of(scenario), new RunSettings("work", 1), lifecycle);
        var handle = new Runner(clock, Thread.ofVirtual().factory(), time -> new ManualDeadlineTimer())
                .start(plan, resources);

        var outcome = assertThrows(ExecutionException.class,
                () -> handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS)).getCause();
        var cleanup = assertThrows(ExecutionException.class,
                () -> handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS)).getCause();
        assertSame(fault, outcome.getCause());
        assertSame(outcome, cleanup);
        assertTrue(closed.get());
    }

    @Test
    void blockedOutcomeObserverDoesNotDelayCleanupFailure() throws Exception {
        var handle = new RunHandle(UUID.randomUUID(), () -> {
        });
        var cause = new IllegalStateException("Finalization failed");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var observer = handle.outcome().whenComplete((outcome, failure) -> {
            entered.countDown();
            RunFixtures.await(release);
        });

        var coordinator = Thread.startVirtualThread(() -> handle.failFinalization(cause));
        try {
            RunFixtures.await(entered);
            var cleanup = assertThrows(ExecutionException.class,
                    () -> handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS)).getCause();
            assertSame(cause, cleanup.getCause());
            assertFalse(observer.toCompletableFuture().isDone());
        } finally {
            release.countDown();
            assertTrue(coordinator.join(java.time.Duration.ofSeconds(5)));
        }

        var observed = assertThrows(ExecutionException.class,
                () -> observer.toCompletableFuture().get(5, TimeUnit.SECONDS)).getCause();
        assertSame(cause, observed.getCause());
    }

    @Test
    void rollbackKeepsTheStartupFailureWhenNeitherPublisherStarts() {
        var startup = new IllegalStateException("Coordinator unavailable");
        var published = new AtomicReference<RunHandle>();
        var scenario = new ScenarioPlan("work", user -> action("pass", context -> true));
        var plan = new RunPlan(List.of(scenario), new RunSettings("work", 1));
        try (var failures = new ThreadStartFailures()) {
            var runner = new Runner(NanoClock.system(), task -> {
                failures.arm(0);
                throw startup;
            }, time -> new ManualDeadlineTimer());

            var thrown = assertThrows(IllegalStateException.class,
                    () -> runner.start(plan, new ResourceScope(), Map.of(), published::set));
            assertSame(startup, thrown);
            assertPublication(published.get(), startup, failures);
        }
    }

    @Test
    void coordinatorPublishesCleanupBeforeInlineOutcomeObserversWhenNeitherPublisherStarts() {
        var snapshot = new LinkageError("Snapshot failure");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var failClock = new AtomicBoolean();
        var lifecycle = new Lifecycle<ScopeContext, ScopeResult>(context -> {
        }, (context, result) -> failClock.set(true));
        var scenario = new ScenarioPlan("work", user -> action("pass", context -> true));
        var plan = new RunPlan(List.of(scenario), new RunSettings("work", 1), lifecycle);

        try (var failures = new ThreadStartFailures()) {
            var clock = new NanoClock(() -> {
                if (failClock.get()) {
                    failures.arm(0);
                    throw snapshot;
                }
                return 0;
            });
            var runner = new Runner(clock, Thread.ofVirtual().factory(), time -> new ManualDeadlineTimer());
            var handle = runner.start(plan, new ResourceScope(), Map.of(),
                    published -> published.outcome().whenComplete((result, failure) -> {
                        entered.countDown();
                        RunFixtures.await(release);
                    }));

            RunFixtures.await(entered);
            assertTrue(handle.cleanup().toCompletableFuture().isDone());
            assertPublication(handle, snapshot, failures);
        } finally {
            release.countDown();
        }
    }

    private static void assertPublication(RunHandle handle, Throwable cause, ThreadStartFailures failures) {
        var cleanup = failureOf(handle.cleanup());
        assertSame(cleanup, failureOf(handle.outcome()));
        assertSame(cause, cleanup.getCause());
        assertArrayEquals(new Throwable[]{failures.rejection}, cause.getSuppressed());
        assertArrayEquals(new Throwable[]{failures.fallback}, failures.rejection.getSuppressed());
    }

    private static Throwable failureOf(CompletionStage<?> stage) {
        return assertThrows(ExecutionException.class,
                () -> stage.toCompletableFuture().get(2, TimeUnit.SECONDS)).getCause();
    }
}
