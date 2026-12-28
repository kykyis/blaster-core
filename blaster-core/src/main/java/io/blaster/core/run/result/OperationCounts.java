package io.blaster.core.run.result;

import java.util.Map;

/** One final outcome per operation. Control cancellations do not contribute latency samples. */
public record OperationCounts(long started, long successes, long errors, long cancelled,
        Map<String, Long> reasons, LatencySummary latency) {
    public OperationCounts {
        reasons = Map.copyOf(reasons);
    }

    public long completed() {
        return successes + errors + cancelled;
    }

    public long unfinished() {
        return started - completed();
    }
}
