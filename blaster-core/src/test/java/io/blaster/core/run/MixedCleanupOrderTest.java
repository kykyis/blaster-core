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
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.RunOutcome;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class MixedCleanupOrderTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ordersScenarioAndUserFailuresByRegistration(boolean userFirst) throws Exception {
        var clock = new ManualDeadlineTimer();
        var enteredShort = new CountDownLatch(1);
        var enteredLong = new CountDownLatch(1);
        var releaseShort = new CountDownLatch(1);
        var releaseLong = new CountDownLatch(1);
        var scenarioFailed = new CountDownLatch(1);
        var userFailed = new CountDownLatch(1);
        var releaseFirstCleanup = new CountDownLatch(1);

        var scenarioFailure = new IllegalStateException("Scenario teardown failed");
        var userFailure = new IllegalArgumentException("User teardown failed");
        var runTeardown = new AtomicReference<ScopeResult>();

        var shortScenario = shortScenario(enteredShort, releaseShort, scenarioFailed, userFirst,
                releaseFirstCleanup, scenarioFailure);
        var longScenario = longScenario(enteredLong, releaseLong, userFailed, userFirst,
                releaseFirstCleanup, userFailure);
        var plan = scheduledPlan(shortScenario, longScenario, runTeardown);

        var runner = new Runner(clock.clock, Thread.ofVirtual().factory(), time -> clock);
        var handle = runner.start(plan);
        try {
            RunFixtures.await(enteredShort);
            RunFixtures.await(enteredLong);

            if (!userFirst) {
                clock.advance(100);
                releaseShort.countDown();
                RunFixtures.await(scenarioFailed);
            }

            clock.advance(userFirst ? 1_000 : 900);
            while (clock.runNextReady()) {
                // End both admission windows before releasing the remaining users.
            }

            releaseLong.countDown();
            RunFixtures.await(userFailed);

            if (userFirst) {
                releaseShort.countDown();
                RunFixtures.await(scenarioFailed);
            }
        } finally {
            releaseShort.countDown();
            releaseLong.countDown();
            releaseFirstCleanup.countDown();
        }

        var first = userFirst ? userFailure : scenarioFailure;
        var second = userFirst ? scenarioFailure : userFailure;
        var outcome = RunFixtures.result(handle);

        assertFailures(outcome, runTeardown, first, second, scenarioFailure, userFailure);
        assertCleanupFailures(handle, first, second);
    }

    private static RunPlan scheduledPlan(ScenarioPlan shortScenario, ScenarioPlan longScenario,
            AtomicReference<ScopeResult> runTeardown) {
        var scheduled = RunPlan.scheduled(List.of(shortScenario, longScenario), List.of(
                ScenarioSchedule.closed("short", new ClosedProfile(1, 1, Duration.ofNanos(100))),
                ScenarioSchedule.closed("long", new ClosedProfile(1, 1, Duration.ofNanos(1_000)))), 2);
        return new RunPlan(scheduled.scenarios(), scheduled.settings(),
                new Lifecycle<>(scope -> {
                }, (scope, result) -> runTeardown.set(result)),
                null, null, null, null, scheduled.schedules());
    }

    private static void assertCleanupFailures(RunHandle handle, Throwable first, Throwable second) {
        var cleanup = assertThrows(ExecutionException.class,
                () -> handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS)).getCause();
        assertSame(first, cleanup.getCause());
        assertArrayEquals(new Throwable[]{second}, cleanup.getSuppressed());
    }

    private static ScenarioPlan shortScenario(CountDownLatch enteredShort, CountDownLatch releaseShort,
            CountDownLatch scenarioFailed, boolean userFirst, CountDownLatch releaseFirstCleanup,
            RuntimeException scenarioFailure) {
        return new ScenarioPlan("short", ignored -> action("short", user -> {
            enteredShort.countDown();
            RunFixtures.await(releaseShort);
            return null;
        }), new Lifecycle<>(scope -> scope.registerResource(() -> {
            scenarioFailed.countDown();
            if (!userFirst) {
                RunFixtures.await(releaseFirstCleanup);
            }
        }), (scope, result) -> {
            throw scenarioFailure;
        }), Lifecycle.none());
    }

    private static ScenarioPlan longScenario(CountDownLatch enteredLong, CountDownLatch releaseLong,
            CountDownLatch userFailed, boolean userFirst, CountDownLatch releaseFirstCleanup,
            RuntimeException userFailure) {
        return new ScenarioPlan("long", ignored -> action("long", user -> {
            enteredLong.countDown();
            RunFixtures.await(releaseLong);
            return null;
        }), Lifecycle.none(), new Lifecycle<>(user -> user.registerResource(() -> {
            userFailed.countDown();
            if (userFirst) {
                RunFixtures.await(releaseFirstCleanup);
            }
        }), (user, result) -> {
            throw userFailure;
        }));
    }

    private static void assertFailures(RunOutcome outcome, AtomicReference<ScopeResult> runTeardown, Throwable first,
            Throwable second, Throwable scenarioFailure, Throwable userFailure) {
        assertEquals(RunOutcome.Status.FAILED, outcome.status());
        assertSame(first, runTeardown.get().failure().cause());
        assertSame(first, outcome.failure().cause());
        assertEquals(Failure.Phase.TEARDOWN, outcome.failure().phase());
        assertEquals(List.of(first, second), outcome.cleanupFailures().stream().map(Failure::cause).toList());

        assertSame(scenarioFailure, outcome.scenarios().get("short").failure().cause());
        assertSame(userFailure, outcome.scenarios().get("long").failure().cause());

        var failedUser = outcome.users().values().stream().filter(user -> user.failure() != null).findFirst()
                .orElseThrow();
        assertSame(userFailure, failedUser.failure().cause());
        assertSame(userFailure, failedUser.cleanupFailures().getFirst().cause());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void preparationAndExecutionFailuresRetainPriorityOverCleanup(boolean failPreparation) throws Exception {
        var workFailure = new IllegalStateException("Work failed");
        var closeFailure = new IllegalArgumentException("User resource failed to close");
        var runTeardown = new AtomicReference<ScopeResult>();
        var scenario = failingScenario(failPreparation, workFailure, closeFailure);
        var plan = new RunPlan(List.of(scenario), new RunSettings("work", 1),
                new Lifecycle<>(scope -> {
                }, (scope, result) -> runTeardown.set(result)));

        var handle = new Runner().start(plan);
        var outcome = RunFixtures.result(handle);

        assertEquals(RunOutcome.Status.FAILED, outcome.status());
        assertSame(workFailure, outcome.failure().cause());
        assertSame(workFailure, runTeardown.get().failure().cause());
        assertSame(workFailure, outcome.users().get(1L).failure().cause());
        assertSame(closeFailure, outcome.cleanupFailures().getFirst().cause());
    }

    private static ScenarioPlan failingScenario(boolean failPreparation, RuntimeException workFailure,
            RuntimeException closeFailure) {
        return new ScenarioPlan("work", user -> {
            throw workFailure;
        },
                Lifecycle.none(), new Lifecycle<>(user -> {
                    user.registerResource(() -> {
                        throw closeFailure;
                    });
                    if (failPreparation) {
                        throw workFailure;
                    }
                }, (user, result) -> {
                }));
    }
}
