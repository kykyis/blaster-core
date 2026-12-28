package io.blaster.core.run.result;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import io.blaster.api.failure.Failure;
import io.blaster.core.lifecycle.ScopeResult;

public record RunOutcome(UUID runId, Status status, Window window, Failure failure, List<Failure> cleanupFailures,
        Map<Long, VuResult> users, List<ActionResult<?>> actions, List<Long> pendingUsers,
        PendingStage pendingStage, ResultCounts actionCounts, ResultCounts iterationCounts,
        HttpMetricsSnapshot httpMetrics, VuHistory vuHistory, Optional<SchedulingSnapshot> scheduling,
        Map<String, ScopeResult> scenarios, Map<String, ScenarioMetrics> scenarioMetrics,
        Map<OperationKey, OperationCounts> operations) {
    public enum Status {
        COMPLETED, STOPPED, FAILED, STOP_INCOMPLETE, ABORTED
    }

    public enum Window {
        NOT_STARTED, PARTIAL, COMPLETE
    }

    public enum PendingStage {
        PREPARATION, VIRTUAL_USERS, CLEANUP
    }

    public RunOutcome(UUID runId, Status status, Window window, Failure failure, List<Failure> cleanupFailures,
            Map<Long, VuResult> users, List<ActionResult<?>> actions, List<Long> pendingUsers,
            PendingStage pendingStage, ResultCounts actionCounts, ResultCounts iterationCounts) {
        this(runId, status, window, failure, cleanupFailures, users, actions, pendingUsers, pendingStage,
                actionCounts, iterationCounts, HttpMetricsSnapshot.empty());
    }

    public RunOutcome(UUID runId, Status status, Window window, Failure failure, List<Failure> cleanupFailures,
            Map<Long, VuResult> users, List<ActionResult<?>> actions, List<Long> pendingUsers,
            PendingStage pendingStage, ResultCounts actionCounts, ResultCounts iterationCounts,
            HttpMetricsSnapshot httpMetrics) {
        this(runId, status, window, failure, cleanupFailures, users, actions, pendingUsers, pendingStage,
                actionCounts, iterationCounts, httpMetrics, VuHistory.of(users.values()));
    }

    public RunOutcome(UUID runId, Status status, Window window, Failure failure, List<Failure> cleanupFailures,
            Map<Long, VuResult> users, List<ActionResult<?>> actions, List<Long> pendingUsers,
            PendingStage pendingStage, ResultCounts actionCounts, ResultCounts iterationCounts,
            HttpMetricsSnapshot httpMetrics, VuHistory vuHistory) {
        this(runId, status, window, failure, cleanupFailures, users, actions, pendingUsers, pendingStage,
                actionCounts, iterationCounts, httpMetrics, vuHistory, Optional.empty());
    }

    public RunOutcome(UUID runId, Status status, Window window, Failure failure, List<Failure> cleanupFailures,
            Map<Long, VuResult> users, List<ActionResult<?>> actions, List<Long> pendingUsers,
            PendingStage pendingStage, ResultCounts actionCounts, ResultCounts iterationCounts,
            HttpMetricsSnapshot httpMetrics, VuHistory vuHistory, Optional<SchedulingSnapshot> scheduling) {
        this(runId, status, window, failure, cleanupFailures, users, actions, pendingUsers, pendingStage,
                actionCounts, iterationCounts, httpMetrics, vuHistory, scheduling, Map.of());
    }

    public RunOutcome(UUID runId, Status status, Window window, Failure failure, List<Failure> cleanupFailures,
            Map<Long, VuResult> users, List<ActionResult<?>> actions, List<Long> pendingUsers,
            PendingStage pendingStage, ResultCounts actionCounts, ResultCounts iterationCounts,
            HttpMetricsSnapshot httpMetrics, VuHistory vuHistory, Optional<SchedulingSnapshot> scheduling,
            Map<String, ScopeResult> scenarios) {
        this(runId, status, window, failure, cleanupFailures, users, actions, pendingUsers, pendingStage,
                actionCounts, iterationCounts, httpMetrics, vuHistory, scheduling, scenarios, Map.of());
    }

    public RunOutcome(UUID runId, Status status, Window window, Failure failure, List<Failure> cleanupFailures,
            Map<Long, VuResult> users, List<ActionResult<?>> actions, List<Long> pendingUsers,
            PendingStage pendingStage, ResultCounts actionCounts, ResultCounts iterationCounts,
            HttpMetricsSnapshot httpMetrics, VuHistory vuHistory, Optional<SchedulingSnapshot> scheduling,
            Map<String, ScopeResult> scenarios, Map<String, ScenarioMetrics> scenarioMetrics) {
        this(runId, status, window, failure, cleanupFailures, users, actions, pendingUsers, pendingStage, actionCounts,
                iterationCounts, httpMetrics, vuHistory, scheduling, scenarios, scenarioMetrics,
                httpMetrics.operations());
    }

    public RunOutcome {
        operations = Map.copyOf(operations);
        cleanupFailures = List.copyOf(cleanupFailures);
        users = Collections.unmodifiableMap(new LinkedHashMap<>(users));
        actions = List.copyOf(actions);
        pendingUsers = List.copyOf(pendingUsers);
        scenarios = Collections.unmodifiableMap(new LinkedHashMap<>(scenarios));
        scenarioMetrics = Collections.unmodifiableMap(new LinkedHashMap<>(scenarioMetrics));
    }
}
