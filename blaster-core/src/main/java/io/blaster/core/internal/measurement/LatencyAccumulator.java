package io.blaster.core.internal.measurement;

import java.util.concurrent.TimeUnit;

import io.blaster.core.run.result.LatencySummary;
import io.blaster.core.run.result.LatencySummary.Limit;
import io.blaster.core.run.result.LatencySummary.Percentile;
import io.blaster.core.run.result.LatencySummary.Value;

import org.HdrHistogram.Histogram;

public final class LatencyAccumulator {
    static final long MAX_MICROS = 60_000_000;
    private static final int SIGNIFICANT_DIGITS = 3;

    private Histogram histogram;
    private long overflow;

    public void record(long durationNanos) {
        long micros = TimeUnit.NANOSECONDS.toMicros(durationNanos);
        if (micros > MAX_MICROS) {
            overflow++;
            return;
        }
        if (histogram == null) {
            histogram = new Histogram(MAX_MICROS, SIGNIFICANT_DIGITS);
        }
        histogram.recordValue(micros);
    }

    public void add(LatencyAccumulator other) {
        overflow += other.overflow;
        if (other.histogram != null) {
            if (histogram == null) {
                histogram = new Histogram(MAX_MICROS, SIGNIFICANT_DIGITS);
            }
            histogram.add(other.histogram);
        }
    }

    public LatencySummary snapshot() {
        long count = histogram == null ? 0 : histogram.getTotalCount();
        return new LatencySummary(count, overflow, percentile(50, count), percentile(95, count), percentile(99, count));
    }

    private Percentile percentile(int percent, long count) {
        long total = count + overflow;
        if (total == 0) {
            return Limit.EMPTY;
        }
        // Split the multiplication to avoid overflowing the rank calculation.
        long rank = total / 100 * percent + (total % 100 * percent + 99) / 100;
        if (rank > count) {
            return Limit.ABOVE_RANGE;
        }
        for (var bucket : histogram.recordedValues()) {
            if (bucket.getTotalCountToThisValue() >= rank) {
                return new Value(Math.min(MAX_MICROS, bucket.getValueIteratedTo()));
            }
        }
        throw new IllegalStateException("Latency rank missing from histogram");
    }
}
