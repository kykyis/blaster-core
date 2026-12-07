package io.blaster.core;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import io.blaster.api.Action;
import io.blaster.api.ActionOutcome;
import io.blaster.api.Failure;
import io.blaster.api.UserContext;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.result.ActionResult;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProtocolActionTest {
    private record Diagnostic(int bytes) {
    }

    @Test
    void keepsClassifiedFailuresAndUsesTheCommonRecoveryBoundary() {
        List<ActionResult<?>> records = new ArrayList<>();
        var actions = new ActionExecutor(NanoClock.system(), () -> null, records::add);
        var failure = new Failure("TIMEOUT", Failure.Phase.BODY, null).withDetail(new Diagnostic(42));
        var action = Action.<String>protocolAction("operation", user -> ActionOutcome.failed(failure))
                .onFailure((original, draft) -> {
                    assertSame(failure, original);
                    assertEquals(42, original.detail(Diagnostic.class).bytes());
                    assertThrows(ClassCastException.class, () -> original.detail(String.class));
                    draft.recover("fallback");
                });

        var result = actions.execute(action, new UserContext(UUID.randomUUID(), "protocol", 1));
        assertEquals("fallback", result.value());
        assertEquals(1, records.size());
        assertSame(result, records.getFirst().outcome());
    }
}
