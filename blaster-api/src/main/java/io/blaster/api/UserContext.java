package io.blaster.api;

import java.util.Objects;
import java.util.UUID;

public record UserContext(UUID runId, String scenarioId, long vuId, UserVariables vars) {
    public UserContext {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(scenarioId, "scenarioId");
        Objects.requireNonNull(vars, "vars");
    }

    public UserContext(UUID runId, String scenarioId, long vuId) {
        this(runId, scenarioId, vuId, new UserVariables());
    }
}
