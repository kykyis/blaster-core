package io.blaster.core.run;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.api.failure.Failure;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.RunOutcome;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class ScenarioCleanupOrderTest {
    @Test
    void preservesTheFirstTeardownFailureWhenThatScopeFinishesCleanupLast() throws Exception {
        var clock = new ManualDeadlineTimer();
        var entered = new CountDownLatch(2);
        var releaseShort = new CountDownLatch(1);
        var releaseLong = new CountDownLatch(1);
        var firstFailureRecorded = new CountDownLatch(1);
        var secondFailureRecorded = new CountDownLatch(1);
        var releaseShortCleanup = new CountDownLatch(1);

        var first = new IllegalStateException("Short scenario teardown");
        var second = new IllegalArgumentException("Long scenario teardown");
        var runTeardown = new AtomicReference<ScopeResult>();

        var shortScenario = scenario("short", entered, releaseShort, first, () -> {
            firstFailureRecorded.countDown();
            RunFixtures.await(releaseShortCleanup);
        });
        var longScenario = scenario("long", entered, releaseLong, second, secondFailureRecorded::countDown);

        var scheduled = RunPlan.scheduled(List.of(shortScenario, longScenario), List.of(
                ScenarioSchedule.closed("short", new ClosedProfile(1, 1, Duration.ofNanos(100))),
                ScenarioSchedule.closed("long", new ClosedProfile(1, 1, Duration.ofNanos(1_000)))), 2);
        var plan = new RunPlan(scheduled.scenarios(), scheduled.settings(),
                new Lifecycle<>(scope -> {
                }, (scope, result) -> runTeardown.set(result)),
                null, null, null, null, scheduled.schedules());

        var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
        var handle = runner.start(plan);
        try {
            RunFixtures.await(entered);
            clock.advance(100);
            releaseShort.countDown();
            RunFixtures.await(firstFailureRecorded);

            clock.advance(900);
            while (clock.runNextReady()) {
                // Close the longer scenario's admission window.
            }
            releaseLong.countDown();
            RunFixtures.await(secondFailureRecorded);
        } finally {
            releaseShort.countDown();
            releaseLong.countDown();
            releaseShortCleanup.countDown();
        }

        var outcome = RunFixtures.result(handle);
        assertFailures(outcome, runTeardown, first, second);

        var cleanup = assertThrows(ExecutionException.class,
                () -> handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS)).getCause();
        assertSame(first, cleanup.getCause());
        assertArrayEquals(new Throwable[]{second}, cleanup.getSuppressed());
    }

    private static void assertFailures(RunOutcome outcome, AtomicReference<ScopeResult> runTeardown, Throwable first,
            Throwable second) {
        assertEquals(RunOutcome.Status.FAILED, outcome.status());
        assertSame(first, runTeardown.get().failure().cause());
        assertSame(first, outcome.failure().cause());
        assertEquals(Failure.Phase.TEARDOWN, outcome.failure().phase());
        assertEquals(List.of(first, second), outcome.cleanupFailures().stream().map(Failure::cause).toList());
        assertSame(first, outcome.scenarios().get("short").failure().cause());
        assertSame(second, outcome.scenarios().get("long").failure().cause());
    }

    private static ScenarioPlan scenario(String id, CountDownLatch entered, CountDownLatch release,
            RuntimeException failure, AutoCloseable resource) {
        return new ScenarioPlan(id, ignored -> action("work", user -> {
            entered.countDown();
            RunFixtures.await(release);
            return null;
        }), failingTeardown(failure, resource), Lifecycle.none());
    }

    private static Lifecycle<ScopeContext, ScopeResult> failingTeardown(RuntimeException failure,
            AutoCloseable resource) {
        return new Lifecycle<>(scope -> scope.registerResource(resource), (scope, result) -> {
            throw failure;
        });
    }
}
