package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import io.blaster.api.context.NamedClients;
import io.blaster.api.failure.Failure;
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
        var primary = new Failure("BROKEN", Failure.Phase.RESOURCE_CLOSE, null);
        for (var result : List.of(
                new VuResult(VuResult.Status.COMPLETED, null, List.of(), List.of(), null),
                new VuResult(VuResult.Status.FAILED, primary, List.of(), List.of(primary, primary), null))) {
            var launch = control.slots().launch("work", user -> new VirtualUser<>(user, () -> result));
            assertTrue(launch.user().join(Duration.ofSeconds(5)));
            control.confirmExit(launch.id(), launch.user(), result);
        }
        control.finish(List.of());
        var result = outcome.get(5, TimeUnit.SECONDS);
        assertEquals(1, result.users().size());
        assertEquals(1, result.vuHistory().omittedUsers());
        assertEquals(1, result.vuHistory().omittedCleanupFailures());
        assertEquals(2, result.vuHistory().exits().total());
        assertEquals(1, result.vuHistory().exits().failed());
        assertSame(primary, result.failure());
    }
}
