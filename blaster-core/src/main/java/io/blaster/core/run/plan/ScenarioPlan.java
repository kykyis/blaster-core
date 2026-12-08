package io.blaster.core.run.plan;

import java.util.Objects;

import io.blaster.api.Scenario;
import io.blaster.api.context.UserContext;
import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ScopeContext;
import io.blaster.core.lifecycle.ScopeResult;
import io.blaster.core.run.result.VuResult;

public record ScenarioPlan(String id, Scenario scenario, Lifecycle<ScopeContext, ScopeResult> lifecycle,
                           Lifecycle<UserContext, VuResult> users) {
    public ScenarioPlan {
        if (Objects.requireNonNull(id, "id").isBlank()) {
            throw new IllegalArgumentException("Scenario ID must not be blank");
        }
        Objects.requireNonNull(scenario, "scenario");
        Objects.requireNonNull(lifecycle, "lifecycle");
        Objects.requireNonNull(users, "users");
    }

    public ScenarioPlan(String id, Scenario scenario) {
        this(id, scenario, Lifecycle.none(), Lifecycle.none());
    }
}
