package io.blaster.core.run;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.blaster.api.context.UserContext;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.core.run.result.VuResult;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class RunnerAbortTest {
    @Test
    void fatalErrorCancelsPeersBeforeTheFailingUsersTeardownCompletes() throws Exception {
        var peerRunning = new CountDownLatch(1);
        var peerInterrupted = new CountDownLatch(1);
        var fatal = new LinkageError("Broken linkage");
        var teardown = new IOException("Teardown failed");
        var hooks = new Lifecycle<UserContext, VuResult>(user -> {
        }, (user, result) -> {
            if (user.vuId() == 1) {
                assertTrue(peerInterrupted.await(5, TimeUnit.SECONDS));
                throw teardown;
            }
        });
        var scenario = new ScenarioPlan("orders", context -> action("step-" + context.vuId(), user -> {
            if (user.vuId() == 1) {
                assertTrue(peerRunning.await(5, TimeUnit.SECONDS));
                throw fatal;
            }
            awaitPeerInterruption(peerRunning, peerInterrupted);
            return null;
        }), Lifecycle.none(), hooks);
        var handle = new Runner().start(new RunPlan(List.of(scenario), new RunSettings("orders", 2)));
        var result = RunFixtures.result(handle);

        assertEquals(RunOutcome.Status.ABORTED, result.status());
        assertSame(fatal, result.failure().cause());
        assertSame(teardown, result.users().get(1L).cleanupFailures().getFirst().cause());
        assertEquals("RUN_STOP", result.users().get(2L).failure().reason());
        assertEquals(1, result.actions().stream().filter(action -> action.name().equals("step-1")).count());
    }

    private static void awaitPeerInterruption(CountDownLatch peerRunning, CountDownLatch peerInterrupted)
            throws InterruptedException {
        peerRunning.countDown();

        try {
            assertFalse(new CountDownLatch(1).await(5, TimeUnit.SECONDS), "Peer never interrupted");
        } catch (InterruptedException exception) {
            peerInterrupted.countDown();
            throw exception;
        }
    }
}
