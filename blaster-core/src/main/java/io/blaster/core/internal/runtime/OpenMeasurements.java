package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.List;
import java.util.TreeMap;

import io.blaster.core.internal.measurement.LatencyAccumulator;
import io.blaster.core.run.plan.ArrivalSlots;
import io.blaster.core.run.plan.ArrivalWait;
import io.blaster.core.run.result.IterationResult;
import io.blaster.core.run.result.ResultCounts;
import io.blaster.core.run.result.SchedulingSnapshot;
import io.blaster.core.run.result.SchedulingSnapshot.DropReason;
import io.blaster.core.run.result.SchedulingSnapshot.IterationTiming;
import io.blaster.core.run.result.SchedulingSnapshot.PressureBucket;

/** Counters owned by the run state lock. No arrival history grows with the profile. */
final class OpenMeasurements {
    record Arrival(long dueAt, long expiresAt) {
    }

    private final ArrivalSlots profile;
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

    OpenMeasurements(ArrivalSlots profile) {
        this(profile, null);
    }

    OpenMeasurements(ArrivalSlots profile, Duration delayThreshold) {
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

    static SchedulingSnapshot aggregate(List<OpenMeasurements> sources, long elapsed, boolean stopped) {
        long planned = 0, due = 0, started = 0, startFailed = 0, cancelled = 0, pending = 0, iterationsStarted = 0;
        long successes = 0, errors = 0, cancelledIterations = 0, withoutTimestamp = 0, unfinished = 0, noIteration = 0;
        var drops = new EnumMap<DropReason, Long>(DropReason.class);
        var pressure = new TreeMap<Long, PressureBucket>();
        var launchLatency = new LatencyAccumulator();
        var iterationLatency = new LatencyAccumulator();

        for (var source : sources) {
            source.finishWindow(elapsed);
            var row = source.snapshot(elapsed, stopped);

            planned += row.plannedSlots();
            due += row.dueSlots();
            started += row.started();
            startFailed += row.startFailed();
            cancelled += row.cancelled();
            pending += row.pending();

            iterationsStarted += row.iterationsStarted();
            successes += row.iterations().succeeded();
            errors += row.iterations().failed();
            cancelledIterations += row.iterations().cancelled();
            withoutTimestamp += row.scheduledToIterationEnd().withoutTimestamp();
            unfinished += row.scheduledToIterationEnd().unfinished();
            noIteration += row.scheduledToIterationEnd().noIteration();

            row.droppedByReason().forEach((reason, count) -> drops.merge(reason, count, Long::sum));
            for (var bucket : row.recentPressure()) {
                pressure.merge(bucket.second(), bucket, OpenMeasurements::addBuckets);
            }

            launchLatency.add(source.startDelay);
            iterationLatency.add(source.scheduledToEnd);
        }

        var timings = new IterationTiming(iterationLatency.snapshot(), withoutTimestamp, cancelledIterations,
                unfinished, noIteration);
        return new SchedulingSnapshot(planned, due, started, drops, startFailed, cancelled, pending,
                iterationsStarted, new ResultCounts(successes, errors, cancelledIterations), launchLatency.snapshot(),
                pressure.values().stream().skip(Math.max(0, pressure.size() - OpenPressure.KEEP)).toList(), timings);
    }

    private static PressureBucket addBuckets(PressureBucket first, PressureBucket second) {
        return new PressureBucket(first.second(), first.plannedDue() + second.plannedDue(),
                first.started() + second.started(), first.capacityBlocked() + second.capacityBlocked(),
                first.schedulerLate() + second.schedulerLate(), first.delayedStarts() + second.delayedStarts());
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
