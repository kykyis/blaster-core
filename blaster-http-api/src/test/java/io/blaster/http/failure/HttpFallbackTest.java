package io.blaster.http.failure;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.action.Action;
import io.blaster.api.check.CheckResult;
import io.blaster.api.failure.Failure;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.HistorySettings;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.http.response.Response;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static io.blaster.api.action.Chain.chain;
import static io.blaster.http.HttpFixtures.raw;
import static io.blaster.http.HttpFixtures.withResponse;
import static org.junit.jupiter.api.Assertions.*;

class HttpFallbackTest {
    @Test
    void appliesRawAndTypedSubstitutionsWithoutRepeatingChecks() throws Exception {
        var original = raw("{");
        var replacement = raw("{\"id\":7}");
        var checks = new AtomicInteger();
        var request = withResponse(original).get("http://localhost").send().check("fail", response -> {
            checks.incrementAndGet();
            return CheckResult.fail();
        });
        var result = run(request.asJson((failure, draft) -> {
            assertSame(original, failure.rawResponse());
            draft.setResponse(replacement);
        }));
        var snapshot = assertInstanceOf(Response.class, result.getFirst().value());
        assertEquals(replacement.asJson().body(), snapshot.body());

        var typed = run(request.asJson((failure, draft) -> draft.setResponse(replacement.asJson())));
        assertEquals(replacement.asJson(), typed.getFirst().value());
        assertEquals(2, checks.get());
    }

    @Test
    void rejectsMalformedAndIncompatibleSubstitutions() throws Exception {
        var request = withResponse(raw("{")).get("http://localhost").send();

        for (var recovered : List.of(
                request.asJson((failure, draft) -> draft.setResponse(raw("{"))),
                request.asJson((failure, draft) -> draft.setResponse(raw("text").asText())))) {
            var result = run(recovered);
            assertEquals(1, result.size());
            var failure = result.getFirst().failure();
            assertEquals("INVALID_FALLBACK_RESPONSE", failure.reason());
            assertEquals(Failure.Phase.ON_FAILURE, failure.phase());
            assertEquals("INVALID_JSON", failure.originalFailure().reason());
        }
    }

    @Test
    void needsAnExplicitScalarValueAfterReplacingTheResponse() throws Exception {
        var extract = withResponse(raw("{}")).get("http://localhost").send().extract().jsonPointer("/id", String.class);
        var absent = extract.onFailure((failure, draft) -> draft.setResponse(raw("{\"id\":\"ignored\"}")));
        var withValue = extract.onFailure((failure, draft) -> {
            draft.setResponse(raw("{\"id\":\"ignored\"}"));
            draft.setValue(null);
        });
        assertFalse(run(absent).getFirst().hasValue());
        assertTrue(run(withValue).getFirst().hasValue());

        var calls = new AtomicInteger();
        var skipped = outcome(new ScenarioPlan("orders", context -> chain(absent)
                .thenWithResult(value -> action("record", user -> calls.incrementAndGet()))));
        assertEquals("REQUIRED_INPUT_MISSING", skipped.users().get(1L).iterations().getFirst().failure().reason());
        assertEquals(0, calls.get());
        outcome(new ScenarioPlan("orders", context -> chain(withValue)
                .thenWithResult(value -> action("record", user -> {
                    assertNull(value);
                    return calls.incrementAndGet();
                }))));
        assertEquals(1, calls.get());
    }

    private static List<io.blaster.api.action.ActionOutcome<?>> run(Action<?> step) throws Exception {
        return outcome(new ScenarioPlan("orders", user -> step)).actions()
                .stream().<io.blaster.api.action.ActionOutcome<?>>map(io.blaster.core.run.result.ActionResult::outcome)
                .toList();
    }

    private static io.blaster.core.run.result.RunOutcome outcome(ScenarioPlan scenario) throws Exception {
        var settings = new RunSettings("orders", 1).withHistory(HistorySettings.debug(4, 1));
        return new Runner().start(new RunPlan(List.of(scenario), settings))
                .outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }
}
