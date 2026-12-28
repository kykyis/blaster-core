package io.blaster.core.run.result;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/** Measurements for one selected scenario, independent of retained action or VU samples. */
public record ScenarioMetrics(Duration profileDuration, long startedUsers, int peakOccupied,
        int peakTarget, int targetUsers, int occupiedUsers, int retiredUsers,
        long iterationsStarted, ResultCounts iterations,
        HttpMetricsSnapshot http, Optional<SchedulingSnapshot> arrivals, Optional<AppliedRevision> revision,
        Map<OperationKey, OperationCounts> operations) {
    public ScenarioMetrics(Duration profileDuration, long startedUsers, int peakOccupied,
            int peakTarget, int targetUsers, int occupiedUsers, int retiredUsers,
            long iterationsStarted, ResultCounts iterations,
            HttpMetricsSnapshot http, Optional<SchedulingSnapshot> arrivals, Optional<AppliedRevision> revision) {
        this(profileDuration, startedUsers, peakOccupied, peakTarget, targetUsers, occupiedUsers, retiredUsers,
                iterationsStarted, iterations, http, arrivals, revision, http.operations());
    }

    public ScenarioMetrics {
        operations = Map.copyOf(operations);
    }
}
