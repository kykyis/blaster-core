package io.blaster.core;

import java.util.List;

import io.blaster.core.run.RunnerStopTest;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.HistorySettings;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;

import org.junit.jupiter.api.Test;

import static io.blaster.api.Action.action;
import static io.blaster.api.Chain.chain;
import static org.junit.jupiter.api.Assertions.*;

class RunHistoryTest {
    @Test
    void countsEveryIterationWhileKeepingOnlySmallSamples() throws Exception {
        var first = action("allocate", user -> new byte[128 * 1024]);
        var scenario = new ScenarioPlan("load", user -> chain(first).thenWithResult(payload ->
                action("consume", context -> {
                    assertEquals(128 * 1024, payload.length);
                    return payload.length;
                })));
        var settings = new RunSettings("load", 1, 1, new IterationPolicy(500, null));
        var result = RunnerStopTest.result(new Runner().start(new RunPlan(List.of(scenario), settings)));

        assertEquals(1000, result.actionCounts().succeeded());
        assertEquals(500, result.iterationCounts().succeeded());
        assertEquals(500, result.users().get(1L).iterationCounts().succeeded());
        assertEquals(32, result.actions().size());
        assertEquals(16, result.users().get(1L).iterations().size());
        assertTrue(result.actions().stream().noneMatch(entry -> entry.outcome().hasValue()));
    }

    @Test
    void keepsFullPayloadsOnlyWithinTheDebugLimits() throws Exception {
        var scenario = new ScenarioPlan("debug", user -> action("value", context -> "sample"));
        var settings = new RunSettings("debug", 1, 1, new IterationPolicy(3, null))
                .withHistory(HistorySettings.debug(1, 0));
        var result = RunnerStopTest.result(new Runner().start(new RunPlan(List.of(scenario), settings)));

        assertEquals(3, result.actionCounts().succeeded());
        assertEquals(1, result.actions().size());
        assertEquals("sample", result.actions().getFirst().outcome().value());
        assertTrue(result.users().get(1L).iterations().isEmpty());
    }
}
