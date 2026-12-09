package io.blaster.core.internal.execution;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.api.check.CheckResult;
import io.blaster.api.context.UserContext;
import io.blaster.api.failure.Failure;
import io.blaster.core.internal.time.NanoClock;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ActionObservationTest {
    @Test
    void observesTheFinalOutcomeWithTheDurationBeforeRecovery() {
        var time = new AtomicLong();
        var events = new ArrayList<String>();
        var user = new UserContext(UUID.randomUUID(), "orders", 1);
        ActionObserver observer = (kind, name) -> {
            events.add("start " + kind + " " + name);
            return (status, reason, nanos) -> events.add(status + " " + reason + " " + nanos);
        };
        var executor = new ActionExecutor(new NanoClock(time::get), new Object(), () -> null, result -> {
        }, observer);
        var failure = new Failure("INVALID_REQUEST", Failure.Phase.BODY,
                new IllegalArgumentException("private detail"));
        var action = Action.<String>measuredProtocolAction("http", "create", (context, invocation) -> {
            time.addAndGet(10);
            return ActionOutcome.failed(failure);
        }).check("unused", value -> CheckResult.pass());

        executor.execute(action, user);
        executor.execute(action.onFailure((original, draft) -> {
            events.add("recover");
            time.set(100);
            draft.recover("fallback");
        }), user);

        assertEquals(List.of("start http create", "ERROR INVALID_REQUEST 10", "start http create", "recover",
                "SUCCESS null 10"), events);
        assertEquals(100L, time.get());
    }
}
