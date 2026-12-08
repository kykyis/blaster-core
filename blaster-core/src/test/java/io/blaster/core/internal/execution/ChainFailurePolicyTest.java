package io.blaster.core.internal.execution;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import io.blaster.api.ActionFailureException;
import io.blaster.api.UserContext;
import io.blaster.core.internal.runtime.VuControl;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.result.ActionResult;
import io.blaster.core.run.result.IterationResult.Status;
import org.junit.jupiter.api.Test;

import static io.blaster.api.Action.action;
import static io.blaster.api.Chain.chain;
import static org.junit.jupiter.api.Assertions.*;

class ChainFailurePolicyTest {
    private final UserContext user = new UserContext(UUID.randomUUID(), "orders", 1);
    private final List<ActionResult<?>> records = new ArrayList<>();
    private final VuControl control = new VuControl(new Object());
    private final IterationExecutor executor = new IterationExecutor(
            new ActionExecutor(new NanoClock(() -> 0), control, records::add));

    @Test
    void skipsDependentFactoryAndKeepsTheFirstFailureAfterIndependentWork() {
        var rejected = new ActionFailureException("REJECTED", "Order rejected");
        var first = action("first", context -> { throw rejected; });
        var independent = action("independent", context -> "checked");
        var steps = chain(first).continueOnFailure()
                .thenWithResult(value -> fail("Dependent factory must be skipped"))
                .then(independent);

        var iteration = executor.execute(context -> steps, user);
        assertEquals(Status.FAILED, iteration.status());
        assertSame(rejected, iteration.failure().cause());
        assertEquals(List.of("first", "independent"), records.stream().map(ActionResult::name).toList());
        assertEquals("checked", records.getLast().outcome().value());
    }

    @Test
    void preservesRequiredInputMissingAndDoesNotPassAStaleValueToSkippedSteps() {
        var noValue = action("noValue", context -> { throw new IllegalStateException(); })
                .onFailure((failure, draft) -> draft.recover());
        var steps = chain(noValue)
                .thenWithResult(value -> fail("First dependent factory must be skipped"))
                .thenWithResult(value -> fail("Second dependent factory must be skipped"))
                .then(action("independent", context -> "fresh"))
                .thenWithResult(value -> action("last", context -> {
                    assertEquals("fresh", value);
                    throw new IllegalArgumentException();
                }))
                .continueOnFailure();

        var iteration = executor.execute(context -> steps, user);
        assertEquals(Status.FAILED, iteration.status());
        assertEquals("REQUIRED_INPUT_MISSING", iteration.failure().reason());
        assertEquals(List.of("noValue", "independent", "last"), records.stream().map(ActionResult::name).toList());
        assertNull(records.getFirst().outcome().failure());
    }

    @Test
    void cancelsTheChainEvenWhenIndependentStepsCouldContinue() {
        var cancel = action("cancel", context -> {
            control.cancel("RUN_STOP");
            return null;
        });
        var steps = chain(cancel).continueOnFailure().then(action("unreached", context -> fail()));
        var iteration = executor.execute(context -> steps, user);
        assertEquals(Status.CANCELLED, iteration.status());
        assertEquals("RUN_STOP", iteration.failure().reason());
        assertEquals(List.of("cancel"), records.stream().map(ActionResult::name).toList());
    }
}
