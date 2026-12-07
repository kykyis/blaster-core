package io.blaster.core.run.result;

import java.util.Map;

/** Immutable HTTP measurements from one run window, keyed by action name. */
public record HttpMetricsSnapshot(Map<String, HttpActionCounts> actions) {
    public HttpMetricsSnapshot {
        actions = Map.copyOf(actions);
    }
}
