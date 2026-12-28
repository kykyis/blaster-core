package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.Optional;
import java.util.function.BooleanSupplier;

import io.blaster.core.internal.measurement.HttpMeasurements;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.ScenarioMetrics;
import io.blaster.core.run.result.SchedulingSnapshot;

/** One selected scenario's exact counters and bounded measurements, under the run state lock. */
final class ScenarioMeasurements {
    final ScenarioSchedule schedule;
    final OpenMeasurements arrivals;
    final ClosedTarget closed;
    final ResultCounter iterations = new ResultCounter();
    final HttpMeasurements measurements;
    long started;
    int peakOccupied;
    int occupied;
    int retired;
    long iterationsStarted;
    long lastWorkEnd;
    long cancelledUsers;

    ScenarioMeasurements(ScenarioSchedule schedule, Object lock, BooleanSupplier measuring,
            OpenMeasurements sharedArrivals) {
        this.schedule = schedule;
        closed = ClosedTarget.forSchedule(schedule);
        arrivals = sharedArrivals != null || schedule.open() == null
                ? sharedArrivals
                : new OpenMeasurements(schedule.arrivals());
        measurements = new HttpMeasurements(lock, measuring);
    }

    void started() {
        started++;
        occupied++;
        peakOccupied = Math.max(occupied, peakOccupied);
    }

    ScenarioMetrics snapshot(long admission, long boundary, boolean stopped) {
        var duration = schedule.duration();
        long horizon = duration.toNanos();
        var rows = arrivals == null
                ? Optional.<SchedulingSnapshot>empty()
                : Optional.of(arrivals.snapshot(admission, stopped));
        int target = closed == null || stopped ? 0 : closed.at(admission);
        long end = Math.min(boundary, Math.max(Math.min(admission, horizon), lastWorkEnd));
        int peak = closed == null ? 0 : closed.peak();
        return new ScenarioMetrics(duration, started, peakOccupied, peak, target, occupied, retired,
                iterationsStarted, iterations.snapshot(), measurements.freeze(admission < 0
                        ? Optional.empty()
                        : Optional.of(Duration.ofNanos(end))),
                rows, closed == null ? Optional.empty() : closed.applied(), measurements.operations());
    }
}
