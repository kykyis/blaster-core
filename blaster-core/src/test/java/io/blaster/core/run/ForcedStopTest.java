package io.blaster.core.run;

import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import static io.blaster.api.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class ForcedStopTest {
    @Test
    void forceStopUsesTheOriginalDeadlineAndInterruptsAUser() throws Exception {
        var now = new AtomicLong();
        var timer = new ManualDeadlineTimer();
        var runner = new Runner(new NanoClock(now::get), Thread.ofVirtual().factory(), clock -> timer);
        var entered = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var scenario = new ScenarioPlan("orders", context -> action("wait", user -> {
            entered.countDown();
            try {
                new CountDownLatch(1).await();
                return null;
            } catch (InterruptedException exception) {
                interrupted.countDown();
                throw exception;
            }
        }));
        var settings = new RunSettings("orders", 1, 1, IterationPolicy.ONCE, null,
                Duration.ofNanos(10), Duration.ofNanos(20));
        var handle = runner.start(new RunPlan(List.of(scenario), settings));

        RunnerStopTest.await(entered);
        handle.stop();
        now.set(9);
        timer.advance(9);
        assertFalse(timer.runNextReady());
        assertEquals(1, interrupted.getCount());
        assertSame(handle.outcome(), handle.stop());
        now.set(10);
        timer.advance(1);
        assertTrue(timer.runNextReady());
        RunnerStopTest.await(interrupted);
        var result = RunnerStopTest.result(handle);
        assertEquals(RunOutcome.Status.STOPPED, result.status());
        assertEquals("RUN_STOP", result.users().get(1L).failure().reason());
    }

    @Test
    void forceStopInterruptsActivePreparation() throws Exception {
        var entering = new CountDownLatch(1);
        var scenario = new ScenarioPlan("orders", context -> fail());
        var settings = new RunSettings("orders", 1, 1, IterationPolicy.ONCE, null,
                Duration.ZERO, Duration.ofSeconds(5));
        var plan = new RunPlan(List.of(scenario), settings, new Lifecycle<>(context -> {
            entering.countDown();
            new CountDownLatch(1).await();
        }, (context, result) -> fail()));
        var handle = new Runner().start(plan);
        RunnerStopTest.await(entering);
        handle.stop();
        var result = RunnerStopTest.result(handle);
        assertEquals(RunOutcome.Status.STOPPED, result.status());
        assertEquals(RunOutcome.Window.NOT_STARTED, result.window());
        assertEquals("RUN_STOP", result.failure().reason());
    }
}
