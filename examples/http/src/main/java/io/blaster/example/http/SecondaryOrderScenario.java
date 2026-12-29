package io.blaster.example.http;

import io.blaster.core.run.plan.ScenarioPlan;

/** Registers the order chain for the secondary HTTP client. */
public final class SecondaryOrderScenario {
    private SecondaryOrderScenario() {
    }

    public static ScenarioPlan plan() {
        return OrderScenario.plan("create-and-confirm-secondary", "secondary");
    }
}
