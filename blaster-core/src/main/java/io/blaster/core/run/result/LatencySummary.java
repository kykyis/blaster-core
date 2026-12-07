package io.blaster.core.run.result;

/** Latency counts and percentiles over final successes and errors. */
public record LatencySummary(long count, long overflow, Percentile p50, Percentile p95, Percentile p99) {
    public sealed interface Percentile permits Value, Limit {
    }

    /** Upper edge of the selected histogram bucket, in microseconds. */
    public record Value(long micros) implements Percentile {
    }

    public enum Limit implements Percentile {
        EMPTY,
        ABOVE_RANGE
    }
}
