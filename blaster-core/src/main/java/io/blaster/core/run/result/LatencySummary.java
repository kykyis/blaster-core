package io.blaster.core.run.result;

/** Counts observations in and above the supported latency range. */
public record LatencySummary(long count, long overflow) {
}
