package io.blaster.core.run.plan;

import java.time.Duration;
import java.util.Objects;

/** Changes one independent closed target from a future run-clock offset. */
public record ClosedRevision(String scenarioId, long expectedRevision, Duration effectiveFrom, int targetUsers) {
    public ClosedRevision {
        Objects.requireNonNull(scenarioId, "scenarioId");
        Objects.requireNonNull(effectiveFrom, "effectiveFrom");
    }
}
