package io.blaster.core.run.result;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

/** Immutable HTTP measurements from one run window, keyed by action name. */
public record HttpMetricsSnapshot(Map<String, HttpActionCounts> actions, HttpActionCounts total,
        Optional<Duration> windowDuration) {
    private static final LatencySummary NO_LATENCY = new LatencySummary(0, 0,
            LatencySummary.Limit.EMPTY, LatencySummary.Limit.EMPTY, LatencySummary.Limit.EMPTY);
    private static final HttpMetricsSnapshot EMPTY = new HttpMetricsSnapshot(Map.of(),
            new HttpActionCounts(0, 0, 0, 0, 0, Map.of(), NO_LATENCY), Optional.empty());

    public static HttpMetricsSnapshot empty() {
        return EMPTY;
    }

    public HttpMetricsSnapshot {
        actions = Map.copyOf(actions);
    }

    /** Project HTTP rows into the common protocol view without recomputing latency. */
    public Map<OperationKey, OperationCounts> operations() {
        Map<OperationKey, OperationCounts> result = new HashMap<>();
        actions.forEach((name, row) -> result.put(new OperationKey("http", name),
                new OperationCounts(row.started(), row.successes(), row.errors(), row.cancelled(),
                        row.reasons(), row.latency())));
        return Map.copyOf(result);
    }

    /** Finalized HTTP actions per second within this snapshot's working window. */
    public OptionalDouble throughput() {
        return throughput(total);
    }

    /** Finalized actions per second for a row in this snapshot. */
    public OptionalDouble throughput(HttpActionCounts row) {
        return throughput(row.completed());
    }

    OptionalDouble throughput(long completed) {
        if (windowDuration.isEmpty() || windowDuration.get().isZero()) {
            return OptionalDouble.empty();
        }
        double seconds = windowDuration.get().toNanos() / 1_000_000_000.0;
        return OptionalDouble.of(completed / seconds);
    }
}
