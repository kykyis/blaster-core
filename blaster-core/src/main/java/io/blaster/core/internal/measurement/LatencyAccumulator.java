package io.blaster.core.internal.measurement;

import java.util.concurrent.TimeUnit;

import io.blaster.core.run.result.LatencySummary;
import org.HdrHistogram.Histogram;

final class LatencyAccumulator {
    static final long MAX_MICROS = 60_000_000;
    private static final int SIGNIFICANT_DIGITS = 3;

    private Histogram histogram;
    private long overflow;

    void record(long durationNanos) {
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

    LatencySummary snapshot() {
        return new LatencySummary(histogram == null ? 0 : histogram.getTotalCount(), overflow);
    }
}
