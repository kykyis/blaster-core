package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.api.context.UserContext;
import io.blaster.api.failure.Failure;
import io.blaster.core.internal.execution.ActionExecutor;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.HistorySettings;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.RunOutcome;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionFinalizationTest {
    private final AtomicLong time = new AtomicLong();
    private final UUID id = UUID.randomUUID();
    private final UserContext user = new UserContext(id, "orders", 1);

    @Test
    void includesCancellationAndHistoryTogetherWhenStopCrossesTheBoundary() throws Exception {
        for (long tick : List.of(5L, 6L, 7L, 8L)) {
            time.set(0);
            var clock = new NanoClock(() -> time.getAndUpdate(now -> now == 0 ? 0 : Math.min(10, now + 1)));
            var run = new RunControl(id, 1, clock, null, 0, 10);
            var result = new CompletableFuture<RunOutcome>();
            var executor = prepare(run, clock, result);

            executor.execute(Action.measuredProtocolAction("http", "get", (context, invocation) -> {
                var stop = Thread.startVirtualThread(run::stop);
                assertTrue(stop.join(Duration.ofSeconds(5)));
                time.set(tick);
                return ActionOutcome.success("ok");
            }), user);

            time.set(10);
            run.finish();

            var outcome = result.get(5, TimeUnit.SECONDS);
            var total = outcome.httpMetrics().total();
            assertEquals(RunOutcome.Status.STOP_INCOMPLETE, outcome.status());
            assertEquals(total, outcome.scenarioMetrics().get("orders").http().total());
            assertEquals(tick < 8 ? 1 : 0, total.cancelled());
            assertEquals(total.cancelled(), outcome.actionCounts().cancelled());
            assertEquals(total.cancelled(), outcome.actions().size());
            assertEquals(0, total.latency().count() + total.latency().overflow());
        }
    }

    @Test
    void countsFinalOutcomesBeyondHistoryAndKeepsUnmeasuredActions() throws Exception {
        var clock = new NanoClock(time::get);
        var run = new RunControl(id, 1, clock, null, 0, 10, new HistorySettings(1, 0, false));
        var result = new CompletableFuture<RunOutcome>();
        var executor = prepare(run, clock, result);
        var failed = Action.<String>measuredProtocolAction("http", "get", (context, invocation) -> ActionOutcome
                .failed(new Failure("INVALID_REQUEST", Failure.Phase.BODY, null)));

        executor.execute(failed, user);
        executor.execute(failed.onFailure((failure, draft) -> draft.recover("ok")), user);
        executor.execute(Action.measuredProtocolAction("http", "get", (context, invocation) -> {
            time.set(Duration.ofSeconds(61).toNanos());
            return ActionOutcome.success("ok");
        }), user);
        executor.execute(Action.action("local", context -> "ok"), user);
        run.finish();

        var outcome = result.get(5, TimeUnit.SECONDS);
        var total = outcome.httpMetrics().total();
        assertEquals(total, outcome.scenarioMetrics().get("orders").http().total());
        assertEquals(2, total.successes());
        assertEquals(1, total.errors());
        assertEquals(1L, total.reasons().get("INVALID_REQUEST"));

        assertEquals(1, total.latency().overflow());
        assertEquals(total.successes() + total.errors(), total.latency().count() + total.latency().overflow());

        assertEquals(3, outcome.actionCounts().succeeded());
        assertEquals(1, outcome.actionCounts().failed());
        assertEquals(1, outcome.actions().size());
        assertEquals("INVALID_REQUEST", outcome.actions().getFirst().outcome().failure().reason());
    }

    private ActionExecutor prepare(RunControl run, NanoClock clock, CompletableFuture<RunOutcome> result) {
        run.attach(result::complete);
        run.configureSchedules(
                List.of(ScenarioSchedule.closed("orders", new ClosedProfile(1, 1, Duration.ofSeconds(1)))));
        assertTrue(run.openWindow());

        var vu = new VuControl(run, clock, 0, null);
        return new ActionExecutor(clock, run, vu::currentCancellation, run.actionObserver("orders"), run::record);
    }
}
