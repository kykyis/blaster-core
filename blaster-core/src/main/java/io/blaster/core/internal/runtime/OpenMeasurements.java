package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.EnumMap;

import io.blaster.core.internal.measurement.LatencyAccumulator;
import io.blaster.core.run.plan.ArrivalWait;
import io.blaster.core.run.plan.OpenProfile;
import io.blaster.core.run.result.IterationResult;
import io.blaster.core.run.result.SchedulingSnapshot;
import io.blaster.core.run.result.SchedulingSnapshot.DropReason;
import io.blaster.core.run.result.SchedulingSnapshot.IterationTiming;

/** Counters owned by the run state lock. No arrival history grows with the profile. */
final class OpenMeasurements {
    record Arrival(long dueAt, long expiresAt) {}

    private final OpenProfile profile;
    private final ArrayDeque<Arrival> queued = new ArrayDeque<>();
    private final OpenPressure pressure;
    private final LatencyAccumulator startDelay = new LatencyAccumulator();
    private final LatencyAccumulator scheduledToEnd = new LatencyAccumulator();
    private final ResultCounter iterations = new ResultCounter();
    private final EnumMap<DropReason, Long> dropped = new EnumMap<>(DropReason.class);
    private long started;
    private long droppedCount;
    private long startFailed;
    private long cancelled;
    private long iterationsStarted;
    private long withoutTimestamp;

    OpenMeasurements(OpenProfile profile) {
        this(profile, null);
    }

    OpenMeasurements(OpenProfile profile, Duration delayThreshold) {
        this.profile = profile;
        pressure = new OpenPressure(profile, delayThreshold);
    }

    Arrival nextArrival() {
        return queued.peekFirst();
    }

    void removeArrival() {
        queued.removeFirst();
    }

    void expireArrival() {
        removeArrival();
        drop(DropReason.QUEUE_EXPIRED, 1);
    }

    void handleCapacity(Arrival arrival, ArrivalWait wait, long elapsed) {
        capacityBlocked(arrival.dueAt(), elapsed);
        if (wait == null) {
            drop(DropReason.NO_VU_SLOT, 1);
        } else if (elapsed >= arrival.expiresAt()) {
            drop(DropReason.QUEUE_EXPIRED, 1);
        } else if (queued.size() == wait.maxDepth()) {
            drop(DropReason.QUEUE_FULL, 1);
        } else {
            queued.addLast(arrival);
        }
    }

    void finishWindow(long elapsed) {
        long end = profile.duration().toNanos();
        if (elapsed < end) {
            return;
        }
        // Every handled slot has an outcome or is still in the FIFO. The remaining suffix was never handled.
        long handled = started + droppedCount + startFailed + cancelled + queued.size();
        if (handled < profile.total()) {
            schedulerLate(handled, profile.total(), end);
        }
        while (!queued.isEmpty() && queued.getFirst().expiresAt() < end) {
            expireArrival();
        }
        drop(DropReason.WINDOW_ENDED, queued.size());
        queued.clear();
    }

    void schedulerLate(long first, long end, long observedAt) {
        drop(DropReason.SCHEDULER_LATE, end - first);
        pressure.late(first, end, observedAt);
    }

    void capacityBlocked(long dueAt, long observedAt) {
        pressure.capacityBlocked(dueAt, observedAt);
    }

    void started(long dueAt, long startedAt) {
        started++;
        startDelay.record(startedAt - dueAt);
        pressure.started(dueAt, startedAt);
    }

    void drop(DropReason reason, long count) {
        if (count > 0) {
            dropped.merge(reason, count, Long::sum);
            droppedCount += count;
        }
    }

    void failedStart() {
        startFailed++;
    }

    void cancel(long count) {
        cancelled += count;
    }

    void iterationStarted() {
        iterationsStarted++;
    }

    void iterationFinished(IterationResult result, long dueAt, long finishedAt) {
        iterations.record(result);
        if (result.status() == IterationResult.Status.CANCELLED) {
            return;
        }
        if (dueAt < 0 || dueAt > finishedAt) {
            withoutTimestamp++;
        } else {
            scheduledToEnd.record(finishedAt - dueAt);
        }
    }

    SchedulingSnapshot snapshot(long elapsed, boolean stopped) {
        long due = profile.dueBy(elapsed);
        long pending = due - started - droppedCount - startFailed - cancelled;
        var counts = iterations.snapshot();
        var timing = new IterationTiming(scheduledToEnd.snapshot(), withoutTimestamp, counts.cancelled(),
                iterationsStarted - counts.total(), started - iterationsStarted);
        return new SchedulingSnapshot(profile.total(), due, started, dropped, startFailed,
                cancelled + (stopped ? pending : 0), stopped ? 0 : pending, iterationsStarted, counts,
                startDelay.snapshot(), pressure.snapshot(elapsed), timing);
    }
}
