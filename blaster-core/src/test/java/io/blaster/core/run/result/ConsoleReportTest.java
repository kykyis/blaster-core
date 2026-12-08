package io.blaster.core.run.result;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import io.blaster.api.failure.Failure;
import io.blaster.core.run.result.LatencySummary.Limit;
import io.blaster.core.run.result.LatencySummary.Value;
import io.blaster.core.run.result.RunOutcome.PendingStage;
import io.blaster.core.run.result.RunOutcome.Status;
import io.blaster.core.run.result.RunOutcome.Window;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ConsoleReportTest {
    @Test
    void formatsOverallAndOrderedRowsIndependentlyOfLocale() {
        var create = new HttpActionCounts(2, 1, 1, 1, 0, Map.of("TIMEOUT", 1L, "UNUSED", 0L),
                new LatencySummary(1, 1, new Value(1_234), Limit.ABOVE_RANGE, Limit.ABOVE_RANGE));
        var confirm = new HttpActionCounts(1, 1, 1, 0, 0, Map.of(),
                new LatencySummary(1, 0, new Value(0), new Value(0), new Value(0)));
        var total = new HttpActionCounts(3, 2, 2, 1, 0, Map.of("TIMEOUT", 1L),
                new LatencySummary(2, 1, new Value(1_234), Limit.ABOVE_RANGE, Limit.ABOVE_RANGE));
        var metrics = new HttpMetricsSnapshot(Map.of("create", create, "confirm", confirm), total,
                Optional.of(Duration.ofMillis(2500)));
        var outcome = outcome(Status.COMPLETED, Window.COMPLETE, null, null, List.of(), metrics);
        var expected = """
                Run status=COMPLETED completeness=complete window=2.500 s pending_vus=0 cleanup_deferred=false
                TOTAL started=3 completed=3 attempts=2 successes=2 errors=1 cancelled=0 unfinished=0 throughput=1.20 actions/s p50=1.234 ms p95=>60000 ms p99=>60000 ms overflow=1
                  reasons "TIMEOUT"=1
                ACTION "confirm" started=1 completed=1 attempts=1 successes=1 errors=0 cancelled=0 unfinished=0 throughput=0.40 actions/s p50=0.000 ms p95=0.000 ms p99=0.000 ms overflow=0
                ACTION "create" started=2 completed=2 attempts=1 successes=1 errors=1 cancelled=0 unfinished=0 throughput=0.80 actions/s p50=1.234 ms p95=>60000 ms p99=>60000 ms overflow=1
                  reasons "TIMEOUT"=1
                """;
        assertEquals(expected, ConsoleReport.format(outcome));

        var previous = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.FRANCE);
            assertEquals(expected, ConsoleReport.format(outcome));
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, previous);
        }
    }

    @Test
    void formatsEmptyWindowWithZeroThroughput() {
        var empty = HttpMetricsSnapshot.empty();
        var metrics = new HttpMetricsSnapshot(empty.actions(), empty.total(), Optional.of(Duration.ofSeconds(1)));
        assertEquals("""
                Run status=COMPLETED completeness=complete window=1.000 s pending_vus=0 cleanup_deferred=false
                TOTAL started=0 completed=0 attempts=0 successes=0 errors=0 cancelled=0 unfinished=0 throughput=0.00 actions/s p50=n/a p95=n/a p99=n/a overflow=0
                """, ConsoleReport.format(outcome(Status.COMPLETED, Window.COMPLETE, null, null, List.of(), metrics)));
    }

    @Test
    void formatsSetupFailureBeforeTheWindowOpens() {
        var failure = new Failure("IllegalStateException", Failure.Phase.SETUP,
                new IllegalStateException("Private detail"));
        assertEquals("""
                Run status=FAILED completeness=not_started window=n/a pending_vus=0 cleanup_deferred=false
                TOTAL started=0 completed=0 attempts=0 successes=0 errors=0 cancelled=0 unfinished=0 throughput=n/a p50=n/a p95=n/a p99=n/a overflow=0
                """, ConsoleReport.format(outcome(Status.FAILED, Window.NOT_STARTED, failure, null,
                List.of(), HttpMetricsSnapshot.empty())));
    }

    @Test
    void formatsPartialOutcomeWithPendingUsersAndNoUnfinishedHttpActions() {
        var empty = HttpMetricsSnapshot.empty();
        var metrics = new HttpMetricsSnapshot(empty.actions(), empty.total(), Optional.of(Duration.ofMillis(250)));
        assertEquals("""
                Run status=STOP_INCOMPLETE completeness=partial window=0.250 s pending_vus=1 cleanup_deferred=true pending_stage=VIRTUAL_USERS
                TOTAL started=0 completed=0 attempts=0 successes=0 errors=0 cancelled=0 unfinished=0 throughput=0.00 actions/s p50=n/a p95=n/a p99=n/a overflow=0
                """, ConsoleReport.format(outcome(Status.STOP_INCOMPLETE, Window.PARTIAL, null,
                PendingStage.VIRTUAL_USERS, List.of(1L), metrics)));
    }

    private static RunOutcome outcome(Status status, Window window, Failure failure, PendingStage pendingStage,
                                      List<Long> pendingUsers, HttpMetricsSnapshot metrics) {
        var empty = new ResultCounts(0, 0, 0);
        return new RunOutcome(UUID.randomUUID(), status, window, failure, List.of(), Map.of(), List.of(),
                pendingUsers, pendingStage, empty, empty, metrics);
    }
}
