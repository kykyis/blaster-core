package io.blaster.api;

import java.util.Objects;
import java.util.UUID;

public record UserContext(UUID runId, String scenarioId, long vuId) {
    public UserContext {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(scenarioId, "scenarioId");
    }
}
