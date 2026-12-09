import io.blaster.core.run.plan.ScenarioPlan;

import static io.blaster.api.action.Action.action;

public final class StarterScenario {
    private StarterScenario() {
    }

    public static ScenarioPlan plan() {
        return new ScenarioPlan("starter", user -> action("sample", context -> "Hello from Blaster"));
    }
}
