package io.blaster.core.run;

import java.util.List;

import io.blaster.api.check.CheckResult;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.ResultCounts;
import io.blaster.core.run.result.RunOutcome;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.assertEquals;

class BusinessOutcomeTest {
    @Test
    void reportsBusinessFailuresSeparatelyFromNormalRunCompletion() throws Exception {
        var scenario = new ScenarioPlan("orders", context -> action("createOrder", user -> "missing")
                .check("orderId", value -> CheckResult.fail("Missing order ID")));
        var plan = new RunPlan(List.of(scenario), new RunSettings("orders", 2));
        var result = RunFixtures.result(new Runner().start(plan));

        assertEquals(RunOutcome.Status.COMPLETED, result.status());
        assertEquals(new ResultCounts(0, 2, 0), result.iterationCounts());
        assertEquals(new ResultCounts(0, 2, 0), result.actionCounts());
    }
}
