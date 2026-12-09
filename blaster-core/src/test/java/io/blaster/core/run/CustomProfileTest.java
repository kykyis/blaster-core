package io.blaster.core.run;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.run.plan.CustomProfile;
import io.blaster.core.run.plan.ProfilePart;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScenarioSchedule;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class CustomProfileTest {
    @Test
    void acceptsAnExternalProfileThroughTheNormalRunner() throws Exception {
        CustomProfile heartbeat = () -> new CustomProfile.Open(BigDecimal.ZERO, Duration.ofSeconds(1),
                List.of(new ProfilePart.Hold(Duration.ofMillis(1))));
        var scenario = new ScenarioPlan("heartbeat", user -> action("work", ignored -> true));
        var plan = RunPlan.scheduled(List.of(scenario), List.of(ScenarioSchedule.custom("heartbeat", heartbeat)), 1);
        var outcome = RunFixtures.result(new Runner().start(plan));
        assertEquals(0, outcome.scenarioMetrics().get("heartbeat").arrivals().orElseThrow().plannedSlots());
        assertTrue(outcome.scenarios().get("heartbeat").succeeded());
    }

    @Test
    void validatesInvalidCurvesAndCapsBeforePreparation() {
        var scenario = new ScenarioPlan("work", user -> fail(),
                new Lifecycle<>(scope -> fail(), (scope, result) -> fail()),
                Lifecycle.none());
        assertThrows(IllegalArgumentException.class, () -> ScenarioSchedule.custom("work",
                () -> new CustomProfile.Closed(1, List.of())));
        var schedule = ScenarioSchedule.custom("work", () -> new CustomProfile.Closed(2,
                List.of(new ProfilePart.Hold(Duration.ofSeconds(1)))));
        assertThrows(IllegalArgumentException.class, () -> RunPlan.scheduled(List.of(scenario), List.of(schedule), 1));
    }
}
