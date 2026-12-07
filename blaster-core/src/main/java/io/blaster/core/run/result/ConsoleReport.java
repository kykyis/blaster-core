package io.blaster.core.run.result;

import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Formats the HTTP measurements captured in a run outcome. */
public final class ConsoleReport {
    private ConsoleReport() {}

    public static String format(RunOutcome outcome) {
        var metrics = outcome.httpMetrics();
        var window = metrics.windowDuration()
                .map(duration -> String.format(Locale.ROOT, "%.3f s", duration.toNanos() / 1_000_000_000.0))
                .orElse("n/a");
        var report = new StringBuilder();
        report.append(String.format(Locale.ROOT, "Run status=%s completeness=%s window=%s pending_vus=%d cleanup_deferred=%s",
                outcome.status(), outcome.window().name().toLowerCase(Locale.ROOT), window,
                outcome.pendingUsers().size(), outcome.pendingStage() != null));
        if (outcome.pendingStage() != null) {
            report.append(" pending_stage=").append(outcome.pendingStage());
        }
        report.append('\n');
        appendRow(report, "TOTAL", metrics.total(), metrics);
        new TreeMap<>(metrics.actions()).forEach((name, row) -> appendRow(report, "ACTION " + quote(name), row, metrics));
        return report.toString();
    }

    private static void appendRow(StringBuilder report, String label, HttpActionCounts row, HttpMetricsSnapshot metrics) {
        var rate = metrics.throughput(row);
        var throughput = rate.isPresent() ? String.format(Locale.ROOT, "%.2f actions/s", rate.getAsDouble()) : "n/a";
        var latency = row.latency();
        report.append(String.format(Locale.ROOT,
                "%s started=%d completed=%d attempts=%d successes=%d errors=%d cancelled=%d unfinished=%d "
                        + "throughput=%s p50=%s p95=%s p99=%s overflow=%d",
                label, row.started(), row.completed(), row.attempts(), row.successes(), row.errors(), row.cancelled(),
                row.unfinished(), throughput, percentile(latency.p50()), percentile(latency.p95()),
                percentile(latency.p99()), latency.overflow())).append('\n');

        var reasons = new TreeMap<>(row.reasons());
        reasons.values().removeIf(count -> count == 0);
        if (!reasons.isEmpty()) {
            report.append("  reasons");
            for (Map.Entry<String, Long> reason : reasons.entrySet()) {
                report.append(' ').append(quote(reason.getKey())).append('=').append(reason.getValue());
            }
            report.append('\n');
        }
    }

    private static String percentile(LatencySummary.Percentile percentile) {
        return switch (percentile) {
            case LatencySummary.Value value -> String.format(Locale.ROOT, "%.3f ms", value.micros() / 1_000.0);
            case LatencySummary.Limit limit -> switch (limit) {
                case EMPTY -> "n/a";
                case ABOVE_RANGE -> ">60000 ms";
            };
        };
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t") + "\"";
    }
}
