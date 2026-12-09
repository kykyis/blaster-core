package io.blaster.core.internal.runtime;

import java.math.BigDecimal;
import java.time.Duration;

import io.blaster.core.run.plan.OpenProfile;
import io.blaster.core.run.result.IterationResult;
import io.blaster.core.run.result.LatencySummary.Limit;
import io.blaster.core.run.result.LatencySummary.Value;
import io.blaster.core.run.result.SchedulingSnapshot.DropReason;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OpenMeasurementsTest {
    @Test
    void assignsPlanAndDelayedStartToTheirOwnBucketsAndKeepsBoundedHistory() {
        var metrics = new OpenMeasurements(new OpenProfile(BigDecimal.ONE, Duration.ofMinutes(2)),
                Duration.ofMillis(50));
        metrics.started(500_000_000L, 2_000_000_000L);
        var pressure = metrics.snapshot(2_000_000_000L, false).recentPressure();
        assertEquals(1, pressure.get(0).plannedDue());
        assertEquals(0, pressure.get(0).started());
        assertEquals(0, pressure.get(1).delayedStarts());
        assertEquals(1, pressure.get(2).started());
        assertEquals(1, pressure.get(2).delayedStarts());
        metrics.schedulerLate(1, 100, 100_000_000_000L);
        var later = metrics.snapshot(100_000_000_000L, false);
        assertEquals(99, later.dropped());
        assertEquals(16, later.recentPressure().size());
        assertEquals(1, later.recentPressure().getFirst().schedulerLate());
        assertEquals(0, later.recentPressure().getLast().delayedStarts());
    }

    @Test
    void distinguishesPlannedDueStartedAndPendingAndFreezesEachSnapshot() {
        var metrics = new OpenMeasurements(new OpenProfile(BigDecimal.valueOf(4), Duration.ofSeconds(1)));
        assertEquals(4, metrics.snapshot(-1, false).plannedSlots());
        assertEquals(0, metrics.snapshot(-1, false).dueSlots());

        metrics.started(125_000_000, 400_000_000);
        metrics.drop(DropReason.NO_VU_SLOT, 1);
        var partial = metrics.snapshot(625_000_000, false);
        assertEquals(3, partial.dueSlots());
        assertEquals(1, partial.started());
        assertEquals(1, partial.dropped());
        assertEquals(1, partial.pending());
        assertEquals(0, partial.iterationsStarted());

        metrics.iterationStarted();
        metrics.iterationFinished(new IterationResult(IterationResult.Status.SUCCESS, null, false, 1), -1, 625_000_000);
        var stopped = metrics.snapshot(625_000_000, true);
        assertEquals(3, stopped.dueSlots());
        assertEquals(1, stopped.cancelled());
        assertEquals(0, stopped.pending());
        assertEquals(1, stopped.iterations().succeeded());
        assertEquals(0, partial.iterations().total());
        assertEquals(1, stopped.scheduledToIterationEnd().withoutTimestamp());
    }

    @Test
    void keepsStartDelayDistinctAndPreservesEmptyZeroAndOverflow() {
        var metrics = new OpenMeasurements(new OpenProfile(BigDecimal.ONE, Duration.ofMinutes(2)));
        assertEquals(Limit.EMPTY, metrics.snapshot(-1, false).startDelay().p95());
        metrics.started(500_000_000L, 500_000_000L);
        metrics.started(1_500_000_000L, 1_500_002_000L);
        metrics.started(2_500_000_000L, 65_000_000_000L);
        var delay = metrics.snapshot(65_000_000_000L, false).startDelay();
        assertEquals(2, delay.count());
        assertEquals(1, delay.overflow());
        assertEquals(new Value(2), delay.p50());
        assertEquals(Limit.ABOVE_RANGE, delay.p95());
    }
}
