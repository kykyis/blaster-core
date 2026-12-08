package io.blaster.core.run.result;

import java.util.Map;

/** An immutable snapshot of open arrivals, actual starts and admitted iterations. */
public record SchedulingSnapshot(long plannedSlots, long dueSlots, long started,
                                 Map<DropReason, Long> droppedByReason,
                                 long startFailed, long cancelled, long pending,
                                 long iterationsStarted, ResultCounts iterations, LatencySummary startDelay) {
    public enum DropReason { SCHEDULER_LATE, NO_VU_SLOT, QUEUE_FULL, QUEUE_EXPIRED, WINDOW_ENDED }

    public SchedulingSnapshot {
        droppedByReason = Map.copyOf(droppedByReason);
    }

    public long dropped() {
        return droppedByReason.values().stream().mapToLong(Long::longValue).sum();
    }
}
