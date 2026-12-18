package io.blaster.core.run;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RunHandoffTest {
    private static RunPlan plan() {
        return new RunPlan(List.of(new ScenarioPlan("work", user -> fail("No VU may start"))),
                new RunSettings("work", 1));
    }

    @Test
    void canStopThePublishedRunBeforeTheCoordinatorStarts() throws Exception {
        var received = new AtomicReference<RunHandle>();
        var handle = new Runner().start(plan(), new ResourceScope(), Map.of(), pending -> {
            received.set(pending);
            pending.stop();
        });
        var result = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertSame(handle, received.get());
        assertEquals(handle.runId(), result.runId());
        assertEquals(RunOutcome.Status.STOPPED, result.status());
        assertEquals(RunOutcome.Window.NOT_STARTED, result.window());
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    void rollsBackResourcesWhenTheHandoffThrows() {
        var scope = new ResourceScope();
        var closed = new AtomicBoolean();
        scope.register(() -> closed.set(true));
        var cause = new IllegalStateException("Cannot hand off the run");
        assertSame(cause, assertThrows(IllegalStateException.class,
                () -> new Runner().start(plan(), scope, Map.of(), handle -> {
                    throw cause;
                })));
        assertTrue(closed.get());
    }

    @Test
    void preservesStartupFailureAndSuppressionOrderAfterHandoff() {
        var startup = new IllegalStateException("Coordinator rejected");
        var resourceFailure = new IllegalArgumentException("Resource close failed");
        var timerFailure = new IllegalStateException("Timer close failed");
        var resources = new ResourceScope();
        resources.register(() -> {
            throw resourceFailure;
        });
        var received = new AtomicReference<RunHandle>();
        var runner = new Runner(NanoClock.system(), task -> {
            throw startup;
        }, clock -> new DeadlineTimer() {
            @Override
            public Ticket schedule(long deadline, Runnable callback) {
                return fail("No timers before coordinator startup");
            }

            @Override
            public void close() {
                throw timerFailure;
            }
        });

        var failure = assertThrows(IllegalStateException.class,
                () -> runner.start(plan(), resources, Map.of(), received::set));

        assertSame(startup, failure);
        assertArrayEquals(new Throwable[]{resourceFailure, timerFailure}, failure.getSuppressed());
        var handle = received.get();
        var outcome = assertThrows(ExecutionException.class,
                () -> handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS)).getCause();
        var cleanup = assertThrows(ExecutionException.class,
                () -> handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS)).getCause();
        assertSame(startup, outcome.getCause());
        assertSame(outcome, cleanup);
    }
}
