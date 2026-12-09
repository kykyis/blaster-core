package io.blaster.core.internal.execution;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.blaster.api.context.UserContext;
import io.blaster.core.internal.runtime.VuControl;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.RunFixtures;
import io.blaster.core.run.result.ActionResult;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class ActionCancellationTest {
    private final VuControl control = new VuControl(new Object());
    private final List<ActionResult<?>> records = new ArrayList<>();
    private final ActionExecutor actions = new ActionExecutor(NanoClock.system(), control.lock(),
            control::currentCancellation, records::add, ActionObserver.NONE);
    private final UserContext user = new UserContext(UUID.randomUUID(), "orders", 1);

    @Test
    void cancellationBeforeActionLeavesNoRecord() {
        control.cancel("RUN_STOP");
        control.cancel("VU_DEADLINE");
        var result = actions.execute(action("skip", context -> fail()), user);
        assertEquals("RUN_STOP", result.failure().reason());
        assertTrue(records.isEmpty());
    }

    @Test
    void cancellationAfterFinalizationLeavesPublishedResultIntact() {
        var result = actions.execute(action("run", context -> 42), user);
        control.cancel("RUN_STOP");
        assertEquals(42, result.value());
        assertSame(result, records.getFirst().outcome());
    }

    @Test
    void cancellationInsideTheHandlerWinsWithoutBlockingTheHandler() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var action = action("run", context -> {
            throw new IOException();
        }).onFailure((failure, draft) -> {
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            draft.recover(42);
        });
        var thread = Thread.ofVirtual().start(() -> actions.execute(action, user));
        try {
            RunFixtures.await(entered);
            control.cancel("RUN_STOP");
        } finally {
            release.countDown();
        }
        assertTrue(thread.join(java.time.Duration.ofSeconds(5)));
        assertEquals(1, records.size());
        assertEquals("RUN_STOP", records.getFirst().outcome().failure().reason());
    }
}
