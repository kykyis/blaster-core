package io.blaster.core.internal.execution;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import io.blaster.api.context.UserContext;
import io.blaster.api.failure.ActionFailureException;
import io.blaster.core.internal.runtime.VuControl;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.result.ActionResult;
import io.blaster.core.run.result.IterationResult.Status;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static io.blaster.api.action.Chain.chain;
import static org.junit.jupiter.api.Assertions.*;

class ChainFailurePolicyTest {
    private final UserContext user = new UserContext(UUID.randomUUID(), "orders", 1);
    private final List<ActionResult<?>> records = new ArrayList<>();
    private final VuControl control = new VuControl(new Object());
    private final IterationExecutor executor = new IterationExecutor(
            new ActionExecutor(new NanoClock(() -> 0), control.lock(), control::currentCancellation, records::add,
                    ActionObserver.NONE));

    @Test
    void skipsDependentFactoryAndKeepsTheFirstFailureAfterIndependentWork() {
        var rejected = new ActionFailureException("REJECTED", "Order rejected");
        var first = action("first", context -> {
            throw rejected;
        });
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
        var noValue = action("noValue", context -> {
            throw new IllegalStateException();
        })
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
    void treatsTheSameActionAsOptionalOrRequiredAtEachOccurrence() {
        var cause = new ActionFailureException("REJECTED", "Order rejected");
        var reusable = action("reusable", context -> {
            throw cause;
        });
        var independent = action("independent", context -> "checked");
        var required = chain(reusable);
        var optional = required.optional()
                .thenWithResult(value -> fail("Dependent factory must be skipped"))
                .then(independent);

        var survived = executor.execute(context -> optional, user);
        var stopped = executor.execute(context -> required.then(action("unreached", active -> fail())), user);

        assertEquals(Status.SUCCESS, survived.status());
        assertEquals(Status.FAILED, stopped.status());
        assertSame(cause, stopped.failure().cause());
        assertSame(cause, records.get(0).outcome().failure().cause());
        assertEquals(records.get(0).outcome(), records.get(2).outcome());
        assertEquals(List.of("reusable", "independent", "reusable"),
                records.stream().map(ActionResult::name).toList());
    }

    @Test
    void supportsOptionalDependentOccurrencesWithoutSuppressingLaterRequiredFailures() {
        var requiredCause = new ActionFailureException("REQUIRED", "Required step failed");
        var steps = chain(action("input", context -> 42))
                .thenWithResult(value -> action("optional", context -> {
                    assertEquals(42, value);
                    throw new IllegalStateException();
                })).optional()
                .then(action("required", context -> {
                    throw requiredCause;
                }))
                .then(action("unreached", context -> fail()));

        var result = executor.execute(context -> steps, user);
        assertEquals(Status.FAILED, result.status());
        assertSame(requiredCause, result.failure().cause());
        assertEquals(List.of("input", "optional", "required"), records.stream().map(ActionResult::name).toList());
        assertEquals("IllegalStateException", records.get(1).outcome().failure().reason());
    }

    @Test
    void optionalStepCannotSuppressVirtualUserCancellation() {
        var cancel = action("optional", context -> {
            control.cancel("VU_DEADLINE");
            return null;
        });
        var steps = chain(cancel).optional().then(action("unreached", context -> fail()));

        var result = executor.execute(context -> steps, user);
        assertEquals(Status.CANCELLED, result.status());
        assertEquals("VU_DEADLINE", result.failure().reason());
        assertEquals(List.of("optional"), records.stream().map(ActionResult::name).toList());
        assertTrue(records.getFirst().cancelled());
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
