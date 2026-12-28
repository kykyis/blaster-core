package io.blaster.cli;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import io.blaster.api.failure.Failure;
import io.blaster.core.lifecycle.ResourceScope;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.HttpMetricsSnapshot;
import io.blaster.core.run.result.OperationCounts;
import io.blaster.core.run.result.OperationKey;
import io.blaster.core.run.result.ResultCounts;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.core.run.result.VuHistory;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RunShutdownTest {
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errors = new ByteArrayOutputStream();
    private final RunShutdown shutdown = new RunShutdown(new PrintStream(output), new PrintStream(errors));

    @Test
    void remembersStopBeforeHandoffAndBoundsUnfinishedStartup() throws Exception {
        shutdown.shutdown(Duration.ZERO);
        assertTrue(errors.toString().contains("startup before the run handle was published"));
        var plan = new RunPlan(List.of(new ScenarioPlan("work", user -> fail("No VU may start"))),
                new RunSettings("work", 1));
        var handle = new Runner().start(plan, new ResourceScope(), Map.of(), shutdown::publish);
        var outcome = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(RunOutcome.Status.STOPPED, outcome.status());
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        shutdown.report(outcome);
        shutdown.shutdown(Duration.ofSeconds(1));
        assertEquals(1, output.toString().lines().filter(line -> line.startsWith("Run status=")).count());
    }

    @Test
    void waitsForTheCommandToFinishWritingItsReportBeforeEndingShutdown() throws Exception {
        var handle = new Runner().start(new RunPlan(
                List.of(new ScenarioPlan("work", user -> io.blaster.api.action.Action.action("work", context -> true))),
                new RunSettings("work", 1)));
        shutdown.publish(handle);
        var outcome = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);

        shutdown.shutdown(Duration.ZERO);
        assertTrue(errors.toString().contains("waiting for the run report"));
        shutdown.report(outcome);
        shutdown.shutdown(Duration.ZERO);
        assertEquals(1, output.toString().lines().filter(line -> line.startsWith("Run status=")).count());
        assertEquals(1, errors.toString().lines().count());
    }

    @Test
    void reportsEqualNamesInProtocolOrderWithoutRequestDiagnostics() {
        var empty = HttpMetricsSnapshot.empty();
        var zero = new ResultCounts(0, 0, 0);
        var sql = new OperationCounts(2, 0, 2, 0, Map.of("id=42", 1L, "payload", 1L), empty.total().latency());
        var queue = new OperationCounts(1, 0, 0, 1, Map.of("RUN_STOP", 1L), empty.total().latency());
        var failure = new Failure("tcp://private", Failure.Phase.BODY, null).withDetail("payload");
        var outcome = new RunOutcome(UUID.randomUUID(), RunOutcome.Status.FAILED, RunOutcome.Window.COMPLETE,
                failure, List.of(), Map.of(), List.of(), List.of(), null, zero, zero, empty,
                new VuHistory(zero, 0, 0), Optional.empty(), Map.of(), Map.of(),
                Map.of(new OperationKey("jms", "lookup"), queue, new OperationKey("jdbc", "lookup"), sql));

        shutdown.report(outcome);

        assertEquals("""
                Run status=FAILED completeness=complete window=n/a pending_vus=0 cleanup_deferred=false
                OPERATION "jdbc" "lookup" started=2 completed=2 successes=0 errors=2 cancelled=0 unfinished=0 throughput=n/a p50=n/a p95=n/a p99=n/a overflow=0
                  reasons "OTHER"=2
                OPERATION "jms" "lookup" started=1 completed=1 successes=0 errors=0 cancelled=1 unfinished=0 throughput=n/a p50=n/a p95=n/a p99=n/a overflow=0
                  reasons "RUN_STOP"=1
                """, output.toString());
        assertEquals("Run failure: OTHER (BODY)" + System.lineSeparator(), errors.toString());
    }

    @Test
    void reportsThePendingUsersOfAnIncompleteStopOnlyOnce() {
        var zero = new ResultCounts(0, 0, 0);
        var outcome = new RunOutcome(UUID.randomUUID(), RunOutcome.Status.STOP_INCOMPLETE, RunOutcome.Window.PARTIAL,
                null, List.of(), Map.of(), List.of(), List.of(1L), RunOutcome.PendingStage.VIRTUAL_USERS, zero, zero);
        shutdown.report(outcome);
        shutdown.report(outcome);
        assertTrue(output.toString().contains("pending_vus=1"));
        assertEquals(1, output.toString().lines().filter(line -> line.startsWith("Run status=")).count());
    }
}
