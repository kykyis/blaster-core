package io.blaster.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.blaster.api.Failure;

public record RunOutcome(UUID runId, Status status, Window window, Failure failure, List<Failure> cleanupFailures,
                         Map<Long, VuResult> users) {
    public enum Status {
        COMPLETED, STOPPED, FAILED
    }

    public enum Window {
        NOT_STARTED, COMPLETE
    }

    public RunOutcome {
        cleanupFailures = List.copyOf(cleanupFailures);
        users = Collections.unmodifiableMap(new LinkedHashMap<>(users));
    }
}
