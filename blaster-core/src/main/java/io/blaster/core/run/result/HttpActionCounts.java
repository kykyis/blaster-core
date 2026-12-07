package io.blaster.core.run.result;

import java.util.Map;

/** Counts and reason codes for one HTTP action name. */
public record HttpActionCounts(long started, long attempts, long successes, long errors, long cancelled,
                               Map<String, Long> reasons, LatencySummary latency) {
    public HttpActionCounts {
        reasons = Map.copyOf(reasons);
    }

    public long completed() {
        return successes + errors + cancelled;
    }

    public long unfinished() {
        return started - completed();
    }
}
