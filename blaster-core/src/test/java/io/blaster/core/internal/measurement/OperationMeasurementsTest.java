package io.blaster.core.internal.measurement;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.api.context.UserContext;
import io.blaster.api.failure.Failure;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.runtime.VuControl;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.core.run.result.LatencySummary.Value;
import io.blaster.core.run.result.OperationKey;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OperationMeasurementsTest {
    @Test
    void measuresUntilRecoveryAndExcludesCancellationFromLatency() {
        var clock = new ManualDeadlineTimer();
        var lock = new Object();
        var control = new VuControl(lock);
        var measurements = new HttpMeasurements(lock);
        var executor = new ActionExecutor(clock.clock, lock, control::currentCancellation, result -> {
        }, measurements);
        var user = new UserContext(UUID.randomUUID(), "orders", 1);

        var send = Action.<String>measuredProtocolAction("controlled", "send", (context, invocation) -> {
            clock.advance(12_000);
            return ActionOutcome.failed(new Failure("TIMEOUT", Failure.Phase.READ, null));
        }).onFailure((failure, draft) -> {
            clock.advance(100_000);
            draft.recover("fallback");
        });
        var read = Action.measuredProtocolAction("controlled", "read", (context, invocation) -> {
            clock.advance(34_000);
            return ActionOutcome.success("value");
        });
        var cancel = Action.measuredProtocolAction("controlled", "read", (context, invocation) -> {
            control.cancel("RUN_STOP");
            return ActionOutcome.success("late");
        });

        assertEquals("fallback", executor.execute(send, user).value());
        executor.execute(read, user);
        executor.execute(cancel, user);
        assertTrue(measurements.freeze(Optional.empty()).actions().isEmpty());

        var sent = measurements.operations().get(new OperationKey("controlled", "send"));
        assertEquals(1, sent.completed());
        assertEquals(1, sent.successes());
        assertEquals(new Value(12), sent.latency().p50());

        var received = measurements.operations().get(new OperationKey("controlled", "read"));
        assertEquals(2, received.completed());
        assertEquals(1, received.cancelled());
        assertEquals(Map.of("RUN_STOP", 1L), received.reasons());
        assertEquals(1, received.latency().count());
        assertEquals(new Value(34), received.latency().p50());
    }
}
