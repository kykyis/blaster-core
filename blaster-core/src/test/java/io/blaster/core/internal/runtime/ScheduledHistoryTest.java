package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import io.blaster.api.context.NamedClients;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.plan.HistorySettings;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.core.run.result.VuResult;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ScheduledHistoryTest {
    @Test
    void countsEveryExitAndKeepsThePrimaryFailureBeyondTheSampleLimit() throws Exception {
        var control = new RunControl(UUID.randomUUID(), 1, NanoClock.system(), null, 0, 0,
                HistorySettings.DEFAULT, NamedClients.empty(), 1);
        var outcome = new CompletableFuture<RunOutcome>();
        control.attach(outcome::complete);
        control.openWindow();

        var primary = new IllegalStateException("First cleanup failed");
        var completed = new VuResult(VuResult.Status.COMPLETED, null, List.of(), List.of(), null);

        var first = control.slots().launch("work", user -> new VirtualUser<>(user, () -> completed));
        assertTrue(first.user().join(Duration.ofSeconds(5)));
        control.confirmExit(first.id(), first.user(), completed);

        var second = launchFailingUser(control, primary);
        assertTrue(second.user().join(Duration.ofSeconds(5)));
        control.confirmExit(second.id(), second.user(), second.user().outcome().toCompletableFuture().join());
        control.finish();

        var result = outcome.get(5, TimeUnit.SECONDS);
        assertEquals(1, result.users().size());
        assertEquals(1, result.vuHistory().omittedUsers());
        assertEquals(1, result.vuHistory().omittedCleanupFailures());
        assertEquals(2, result.vuHistory().exits().total());
        assertEquals(1, result.vuHistory().exits().failed());
        assertSame(primary, result.failure().cause());
        assertEquals(1, result.cleanupFailures().size());
    }

    private static VuAdmission.Result launchFailingUser(RunControl control, RuntimeException primary) {
        return control.slots().launch("work", user -> new VirtualUser<>(user, () -> {
            var cleanup = control.userCleanup();
            cleanup.closeResource(() -> {
                throw primary;
            }, error -> fail(error));
            cleanup.closeResource(() -> {
                throw new IllegalStateException("Omitted cleanup");
            }, error -> fail(error));
            return new VuResult(VuResult.Status.FAILED, cleanup.primary(null), List.of(), cleanup.all(), null);
        }));
    }
}
