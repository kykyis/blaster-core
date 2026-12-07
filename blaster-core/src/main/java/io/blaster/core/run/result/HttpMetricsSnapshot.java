package io.blaster.core.run.result;

import java.util.Map;

/** Immutable HTTP measurements from one run window, keyed by action name. */
public record HttpMetricsSnapshot(Map<String, HttpActionCounts> actions, HttpActionCounts total) {
    private static final LatencySummary NO_LATENCY = new LatencySummary(0, 0,
            LatencySummary.Limit.EMPTY, LatencySummary.Limit.EMPTY, LatencySummary.Limit.EMPTY);
    private static final HttpMetricsSnapshot EMPTY = new HttpMetricsSnapshot(Map.of(),
            new HttpActionCounts(0, 0, 0, 0, 0, Map.of(), NO_LATENCY));

    public static HttpMetricsSnapshot empty() {
        return EMPTY;
    }

    public HttpMetricsSnapshot {
        actions = Map.copyOf(actions);
    }
}
