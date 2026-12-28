package io.blaster.core.run.result;

import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Formats the measurements captured in a run outcome. */
public final class ConsoleReport {
    private ConsoleReport() {
    }

    public static String format(RunOutcome outcome) {
        var metrics = outcome.httpMetrics();
        var window = metrics.windowDuration()
                .map(duration -> String.format(Locale.ROOT, "%.3f s", duration.toNanos() / 1_000_000_000.0))
                .orElse("n/a");

        var report = new StringBuilder();
        report.append(
                String.format(Locale.ROOT, "Run status=%s completeness=%s window=%s pending_vus=%d cleanup_deferred=%s",
                        outcome.status(), outcome.window().name().toLowerCase(Locale.ROOT), window,
                        outcome.pendingUsers().size(), outcome.pendingStage() != null));
        if (outcome.pendingStage() != null) {
            report.append(" pending_stage=").append(outcome.pendingStage());
        }
        report.append('\n');

        outcome.scheduling().ifPresent(scheduling -> appendScheduling(report, scheduling));
        boolean mixed = outcome.operations().keySet().stream().anyMatch(key -> !"http".equals(key.kind()));
        if (!mixed || !metrics.actions().isEmpty()) {
            var prefix = mixed ? "HTTP " : "";
            appendRow(report, prefix + "TOTAL", metrics.total(), metrics);
            new TreeMap<>(metrics.actions())
                    .forEach((name, row) -> appendRow(report, prefix + "ACTION " + quote(name), row, metrics));
        }

        appendOperations(report, "", outcome.operations(), metrics);
        outcome.scenarioMetrics().forEach((id, scenario) -> appendScenario(report, id, scenario, outcome));
        return report.toString();
    }

    private static void appendScenario(StringBuilder report, String id, ScenarioMetrics scenario, RunOutcome outcome) {
        var name = quote(id);
        var result = outcome.scenarios().get(id);
        var iterations = scenario.iterations();
        report.append(String.format(Locale.ROOT,
                "SCENARIO %s mode=%s status=%s profile=%.3f s started_vus=%d peak_occupied=%d occupied=%d retiring=%d%n",
                name, scenario.arrivals().isPresent() ? "open" : "closed", result == null ? "n/a" : result.status(),
                scenario.profileDuration().toNanos() / 1_000_000_000.0, scenario.startedUsers(),
                scenario.peakOccupied(), scenario.occupiedUsers(), scenario.retiredUsers()));
        if (scenario.arrivals().isEmpty()) {
            report.append(String.format(Locale.ROOT, "  CLOSED peak_target=%d target=%d%n",
                    scenario.peakTarget(), scenario.targetUsers()));
            scenario.revision().ifPresent(revision -> report.append(String.format(Locale.ROOT,
                    "  revision=%d requested_ns=%d applied_ns=%d target=%d%n", revision.revision(),
                    revision.requestedOffset().toNanos(), revision.appliedOffset().toNanos(), revision.targetUsers())));
        } else {
            var detail = new StringBuilder();
            appendScheduling(detail, scenario.arrivals().orElseThrow());
            report.append(detail.toString().indent(2));
        }
        report.append(String.format(Locale.ROOT,
                "  iterations started=%d succeeded=%d failed=%d cancelled=%d unfinished=%d%n",
                scenario.iterationsStarted(), iterations.succeeded(), iterations.failed(), iterations.cancelled(),
                scenario.iterationsStarted() - iterations.total()));
        appendRow(report, "  HTTP", scenario.http().total(), scenario.http());
        appendOperations(report, "  ", scenario.operations(), scenario.http());
    }

    private static void appendOperations(StringBuilder report, String indent,
            Map<OperationKey, OperationCounts> operations, HttpMetricsSnapshot metrics) {
        var order = Comparator.comparing(OperationKey::kind).thenComparing(OperationKey::name);
        var keys = operations.keySet().stream().filter(key -> !"http".equals(key.kind())).sorted(order).toList();

        for (var key : keys) {
            var label = indent + "OPERATION " + quote(key.kind()) + " " + quote(key.name());
            appendCounts(report, label, operations.get(key), "", metrics);
        }
    }

    private static void appendScheduling(StringBuilder report, SchedulingSnapshot scheduling) {
        report.append(String.format(Locale.ROOT,
                "OPEN planned=%d due=%d started=%d dropped=%d start_failed=%d cancelled=%d pending=%d iterations_started=%d%n",
                scheduling.plannedSlots(), scheduling.dueSlots(), scheduling.started(), scheduling.dropped(),
                scheduling.startFailed(), scheduling.cancelled(), scheduling.pending(),
                scheduling.iterationsStarted()));
        if (!scheduling.droppedByReason().isEmpty()) {
            report.append("  drops");
            new TreeMap<>(scheduling.droppedByReason())
                    .forEach((reason, count) -> report.append(' ').append(reason).append('=').append(count));
            report.append('\n');
        }

        appendSchedulingLatency(report, "start_delay", scheduling.startDelay());
        var timing = scheduling.scheduledToIterationEnd();
        report.append(String.format(Locale.ROOT,
                "  iteration_timing observed=%d without_timestamp=%d cancelled=%d unfinished=%d no_iteration=%d%n",
                timing.observed(), timing.withoutTimestamp(), timing.cancelled(), timing.unfinished(),
                timing.noIteration()));
        appendSchedulingLatency(report, "scheduled_to_iteration_end", timing.latency());

        long blocked = 0;
        long late = 0;
        long delayed = 0;
        for (var bucket : scheduling.recentPressure()) {
            blocked += bucket.capacityBlocked();
            late += bucket.schedulerLate();
            delayed += bucket.delayedStarts();
        }

        report.append(String.format(Locale.ROOT,
                "  recent_pressure buckets=%d capacity_blocked=%d scheduler_late=%d delayed_starts=%d%n",
                scheduling.recentPressure().size(), blocked, late, delayed));
    }

    private static void appendSchedulingLatency(StringBuilder report, String label, LatencySummary latency) {
        report.append(String.format(Locale.ROOT, "  %s samples=%d overflow=%d p50=%s p95=%s p99=%s%n",
                label, latency.count(), latency.overflow(), percentile(latency.p50()), percentile(latency.p95()),
                percentile(latency.p99())));
    }

    private static void appendRow(StringBuilder report, String label, HttpActionCounts row,
            HttpMetricsSnapshot metrics) {
        var counts = new OperationCounts(row.started(), row.successes(), row.errors(), row.cancelled(),
                row.reasons(), row.latency());
        appendCounts(report, label, counts, " attempts=" + row.attempts(), metrics);
    }

    private static void appendCounts(StringBuilder report, String label, OperationCounts row, String attempts,
            HttpMetricsSnapshot metrics) {
        var rate = metrics.throughput(row.completed());
        var throughput = rate.isPresent() ? String.format(Locale.ROOT, "%.2f actions/s", rate.getAsDouble()) : "n/a";
        var latency = row.latency();
        report.append(String.format(Locale.ROOT,
                "%s started=%d completed=%d%s successes=%d errors=%d cancelled=%d unfinished=%d "
                        + "throughput=%s p50=%s p95=%s p99=%s overflow=%d",
                label, row.started(), row.completed(), attempts, row.successes(), row.errors(), row.cancelled(),
                row.unfinished(), throughput, percentile(latency.p50()), percentile(latency.p95()),
                percentile(latency.p99()), latency.overflow())).append('\n');

        var reasons = new TreeMap<String, Long>();
        row.reasons().forEach((code, count) -> reasons.merge(OperationCounts.reasonCode(code), count, Long::sum));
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
