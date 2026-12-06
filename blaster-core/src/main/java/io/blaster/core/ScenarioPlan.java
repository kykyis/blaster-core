package io.blaster.core;

import java.util.Objects;

import io.blaster.api.Scenario;
import io.blaster.api.UserContext;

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
