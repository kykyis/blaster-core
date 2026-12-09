package io.blaster.core.internal.measurement;

import java.util.Optional;

import io.blaster.core.internal.execution.ActionObserver.Status;
import io.blaster.core.run.result.LatencySummary.Limit;
import io.blaster.core.run.result.LatencySummary.Value;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LatencyAccumulatorTest {
    @Test
    void reportsEmptyZeroAndTheLogicalUpperBound() {
        var sample = new LatencyAccumulator();
        assertEquals(Limit.EMPTY, sample.snapshot().p50());

        sample.record(0);
        sample.record(999);
        sample.record(60_000_000_999L);
        sample.record(60_000_001_000L);
        var summary = sample.snapshot();
        assertEquals(new Value(0), summary.p50());
        assertEquals(Limit.ABOVE_RANGE, summary.p95());
        assertEquals(Limit.ABOVE_RANGE, summary.p99());

        var atLimit = new LatencyAccumulator();
        atLimit.record(60_000_000_000L);
        assertEquals(new Value(60_000_000), atLimit.snapshot().p99());
    }

    @Test
    void combinesErrorLatencyAndOverflowBeforeSelectingRanks() {
        var measurements = new HttpMeasurements(new Object());
        for (int i = 0; i < 18; i++) {
            measurements.start("http", "fast").finish(Status.SUCCESS, null, 1_000);
        }
        measurements.start("http", "slow").finish(Status.ERROR, "TIMEOUT", 20_000_000);
        measurements.start("http", "slow").finish(Status.ERROR, "TIMEOUT", 60_000_001_000L);
        var snapshot = measurements.freeze(Optional.empty());
        var summary = snapshot.total().latency();

        assertEquals(19, summary.count());
        assertEquals(1, summary.overflow());
        assertEquals(new Value(1), summary.p50());
        assertEquals(new Value(20_015), summary.p95());
        assertEquals(Limit.ABOVE_RANGE, summary.p99());
        assertEquals(20, snapshot.total().completed());
        assertEquals(2L, snapshot.total().reasons().get("TIMEOUT"));
    }
}
