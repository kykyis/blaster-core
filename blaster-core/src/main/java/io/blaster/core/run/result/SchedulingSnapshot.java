package io.blaster.core.run.result;

import java.util.List;
import java.util.Map;

/** An immutable snapshot of open arrivals, actual starts and admitted iterations. */
public record SchedulingSnapshot(long plannedSlots, long dueSlots, long started,
                                 Map<DropReason, Long> droppedByReason,
                                 long startFailed, long cancelled, long pending,
                                 long iterationsStarted, ResultCounts iterations, LatencySummary startDelay,
                                 List<PressureBucket> recentPressure, IterationTiming scheduledToIterationEnd) {
    public enum DropReason { SCHEDULER_LATE, NO_VU_SLOT, QUEUE_FULL, QUEUE_EXPIRED, WINDOW_ENDED }

    /** One second on the run clock. Plans use the due time and starts use the actual start time. */
    public record PressureBucket(long second, long plannedDue, long started, long capacityBlocked,
                                 long schedulerLate, long delayedStarts) {}

    /** Coverage of slot-to-iteration timing for actual VU starts. */
    public record IterationTiming(LatencySummary latency, long withoutTimestamp,
                                  long cancelled, long unfinished, long noIteration) {
        public long observed() {
            return latency.count() + latency.overflow();
        }
    }

    public SchedulingSnapshot {
        droppedByReason = Map.copyOf(droppedByReason);
        recentPressure = List.copyOf(recentPressure);
    }

    public long dropped() {
        return droppedByReason.values().stream().mapToLong(Long::longValue).sum();
    }
}
