package io.blaster.core.internal.measurement;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.api.context.UserContext;
import io.blaster.api.failure.Failure;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.execution.ActionObserver.Status;
import io.blaster.core.internal.execution.IterationExecutor;
import io.blaster.core.internal.runtime.VuControl;
import io.blaster.core.internal.time.NanoClock;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Chain.chain;
import static org.junit.jupiter.api.Assertions.*;

class HttpMeasurementsTest {
    @Test
    void groupsByNameAndOnlyCountsExecutedActions() {
        var lock = new Object();
        var measurements = new HttpMeasurements(lock);
        var executor = new IterationExecutor(
                new ActionExecutor(NanoClock.system(), lock, new VuControl(lock)::currentCancellation,
                        result -> {
                        }, measurements));
        var user = new UserContext(UUID.randomUUID(), "orders", 1);

        var ok = Action.measuredProtocolAction("http", "create", (context, invocation) -> ActionOutcome.success("id"));
        var failed = Action.measuredProtocolAction("http", "create", (context, invocation) -> ActionOutcome
                .failed(new Failure("INVALID_REQUEST", Failure.Phase.BODY, null)));
        var skipped = Action.measuredProtocolAction("http", "confirm", (context, invocation) -> fail());
        executor.execute(context -> ok, user);
        executor.execute(context -> chain(failed).then(skipped), user);

        var rows = measurements.freeze(Optional.empty()).actions();
        assertEquals(List.of("create"), List.copyOf(rows.keySet()));
        var row = rows.get("create");
        assertEquals(2, row.started());
        assertEquals(2, row.completed());
        assertEquals(0, row.attempts());
        assertEquals(1, row.successes());
        assertEquals(1, row.errors());
        assertEquals(Map.of("INVALID_REQUEST", 1L), row.reasons());
    }

    @Test
    void countsOneAttemptWhenAFailedExchangeRecovers() {
        var lock = new Object();
        var measurements = new HttpMeasurements(lock);
        var executor = new ActionExecutor(NanoClock.system(), lock, new VuControl(lock)::currentCancellation,
                result -> {
                }, measurements);
        var user = new UserContext(UUID.randomUUID(), "orders", 1);
        var action = Action.<String>measuredProtocolAction("http", "create", (context, invocation) -> {
            invocation.attempt().run();
            invocation.attempt().run();
            return ActionOutcome.failed(new Failure("TIMEOUT", Failure.Phase.READ, null));
        }).onFailure((failure, draft) -> draft.recover("fallback"));

        assertEquals("fallback", executor.execute(action, user).value());
        var row = measurements.freeze(Optional.empty()).actions().get("create");
        assertEquals(1, row.attempts());
        assertEquals(1, row.completed());
        assertEquals(1, row.successes());
        assertTrue(row.reasons().isEmpty());
    }

    @Test
    void countsInRangeSamplesAndOverflowButExcludesCancellation() {
        var measurements = new HttpMeasurements(new Object());
        measurements.start("http", "create").finish(Status.SUCCESS, null, 0);
        measurements.start("http", "create").finish(Status.SUCCESS, null, 999);
        measurements.start("http", "create").finish(Status.ERROR, "TIMEOUT", 60_000_000_999L);
        measurements.start("http", "create").finish(Status.ERROR, "TIMEOUT", 60_000_001_000L);
        measurements.start("http", "create").finish(Status.CANCELLED, "RUN_STOP", 60_000_001_000L);

        var row = measurements.freeze(Optional.empty()).actions().get("create");
        assertEquals(3, row.latency().count());
        assertEquals(1, row.latency().overflow());
        assertEquals(row.successes() + row.errors(), row.latency().count() + row.latency().overflow());
    }

    @Test
    void groupsCancellationCodesAndRejectsDuplicateFinalization() {
        var measurements = new HttpMeasurements(new Object());
        for (String code : List.of("VU_DEADLINE", "RUN_STOP", "INTERRUPTED")) {
            var call = measurements.start("http", "create");
            call.finish(Status.CANCELLED, code, 1);
            assertThrows(IllegalStateException.class, () -> call.finish(Status.SUCCESS, null, 2));
        }
        measurements.start("other", "ignored").finish(Status.SUCCESS, null, 0);
        var row = measurements.freeze(Optional.empty()).actions().get("create");
        assertEquals(3, row.completed());
        assertEquals(3, row.cancelled());
        assertEquals(Map.of("VU_DEADLINE", 1L, "RUN_STOP", 1L, "INTERRUPTED", 1L), row.reasons());
        assertFalse(measurements.freeze(Optional.empty()).actions().containsKey("ignored"));
    }
}
