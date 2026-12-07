package io.blaster.core.run;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.api.UserContext;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.internal.runtime.RunControl;
import io.blaster.core.internal.runtime.VirtualUser;
import io.blaster.core.internal.runtime.VuAdmission;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.core.run.result.VuResult;
import org.junit.jupiter.api.Test;

import static io.blaster.api.Action.action;
import static org.junit.jupiter.api.Assertions.*;

public class RunnerStopTest {
    @Test
    void stopsBeforeEnteringPreparation() throws Exception {
        var release = new CountDownLatch(1);
        var exits = new AtomicInteger();
        var resources = new ResourceScope();
        resources.register(exits::incrementAndGet);
        var runner = new Runner(NanoClock.system(), task -> Thread.ofVirtual().unstarted(() -> {
            await(release);
            task.run();
        }));
        var scenario = new ScenarioPlan("orders", context -> fail());
        var plan = new RunPlan(List.of(scenario), new RunSettings("orders", 1),
                new Lifecycle<>(context -> fail("Run setup must not start"), (context, result) -> fail()));
        var handle = runner.start(plan, resources);
        try {
            assertSame(handle.outcome(), handle.stop());
            assertSame(handle.outcome(), handle.stop());
        } finally {
            release.countDown();
        }
        var result = result(handle);
        assertEquals(RunOutcome.Status.STOPPED, result.status());
        assertEquals(RunOutcome.Window.NOT_STARTED, result.window());
        assertEquals(1, exits.get());
    }

    @Test
    void stopsInsideUserSetupAndSkipsTheFirstIteration() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var teardown = new AtomicInteger();
        var users = new Lifecycle<UserContext, VuResult>(context -> {
            entered.countDown();
            await(release);
        }, (context, outcome) -> teardown.incrementAndGet());
        var scenario = new ScenarioPlan("orders", context -> fail(), Lifecycle.none(), users);
        var handle = new Runner().start(new RunPlan(List.of(scenario), new RunSettings("orders", 1)));
        try {
            await(entered);
            handle.stop();
        } finally {
            release.countDown();
        }
        assertEquals("STOPPED_BEFORE_FIRST_ITERATION", result(handle).users().get(1L).detail());
        assertEquals(1, teardown.get());
    }

    @Test
    void allowsTheCurrentIterationToCompleteWhenStopIsCalledFromTheUser() throws Exception {
        var release = new CountDownLatch(1);
        var handleRef = new AtomicReference<RunHandle>();
        var attempts = new AtomicInteger();
        var scenario = new ScenarioPlan("orders", context -> action("stop", user -> {
            await(release);
            attempts.incrementAndGet();
            var handle = handleRef.get();
            assertSame(handle.outcome(), handle.stop());
            return true;
        }));
        var settings = new RunSettings("orders", 1, 1, new IterationPolicy(2, null));
        var handle = new Runner().start(new RunPlan(List.of(scenario), settings));
        handleRef.set(handle);
        release.countDown();

        var outcome = result(handle);
        assertEquals(RunOutcome.Status.STOPPED, outcome.status());
        assertEquals(1, attempts.get());
        assertTrue(outcome.users().get(1L).iterations().getFirst().succeeded());
    }

    @Test
    void closesAdmissionBetweenReservationAndThreadStart() throws Exception {
        var control = new RunControl(java.util.UUID.randomUUID(), 1);
        var constructing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var launch = new AtomicReference<VuAdmission.Result>();
        var caller = Thread.ofVirtual().start(() -> launch.set(control.slots().launch("orders", context -> {
            constructing.countDown();
            await(release);
            return new VirtualUser<>(context, () -> fail("User must not start"));
        })));
        try {
            await(constructing);
            control.stop();
        } finally {
            release.countDown();
        }
        assertTrue(caller.join(java.time.Duration.ofSeconds(5)));
        assertEquals(VuAdmission.Status.ADMISSION_CLOSED, launch.get().status());
        assertTrue(control.slots().activeIds().isEmpty());
    }

    public static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }

    public static RunOutcome result(RunHandle handle) throws Exception {
        return handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }
}
