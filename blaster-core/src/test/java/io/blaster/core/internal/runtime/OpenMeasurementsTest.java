package io.blaster.core.internal.runtime;

import java.math.BigDecimal;
import java.time.Duration;

import io.blaster.core.run.plan.OpenProfile;
import io.blaster.core.run.result.IterationResult;
import io.blaster.core.run.result.SchedulingSnapshot.DropReason;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OpenMeasurementsTest {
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
        metrics.iterationFinished(new IterationResult(IterationResult.Status.SUCCESS, null, false, 1));
        var stopped = metrics.snapshot(625_000_000, true);
        assertEquals(3, stopped.dueSlots());
        assertEquals(1, stopped.cancelled());
        assertEquals(0, stopped.pending());
        assertEquals(1, stopped.iterations().succeeded());
        assertEquals(0, partial.iterations().total());
    }
}
