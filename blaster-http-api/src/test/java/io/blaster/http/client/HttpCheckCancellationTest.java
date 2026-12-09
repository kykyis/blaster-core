package io.blaster.http.client;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.check.CheckResult;
import io.blaster.api.failure.Failure;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;

import org.junit.jupiter.api.Test;

import static io.blaster.http.HttpFixtures.raw;
import static io.blaster.http.HttpFixtures.withResponse;
import static org.junit.jupiter.api.Assertions.*;

class HttpCheckCancellationTest {
    @Test
    void interruptsTheRequestPipelineBeforeTheNextCheckAndExtraction() throws Exception {
        var later = new AtomicInteger();
        var handler = new AtomicInteger();
        var request = withResponse(raw("{")).get("http://localhost").send().check("cancel", response -> {
            Thread.currentThread().interrupt();
            return CheckResult.pass();
        }).check("later", response -> {
            later.incrementAndGet();
            return CheckResult.pass();
        });
        var step = request.extract().jsonPointer("/id", String.class)
                .onFailure((failure, draft) -> handler.incrementAndGet());
        var plan = new RunPlan(List.of(new ScenarioPlan("cancel", user -> step)), new RunSettings("cancel", 1));
        var result = new Runner().start(plan).outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);

        var failure = result.actions().getFirst().outcome().failure();
        assertEquals("INTERRUPTED", failure.reason());
        assertEquals(Failure.Phase.CHECK, failure.phase());
        assertEquals("cancel", failure.check().name());
        assertEquals(0, later.get());
        assertEquals(0, handler.get());
    }

    @Test
    void honoursTheRunnerDeadlineEvenIfTheUserCheckClearsTheThreadFlag() throws Exception {
        var callbacks = new AtomicInteger();
        var request = withResponse(raw("{")).get("http://localhost").send().check("deadline", response -> {
            try {
                assertFalse(new java.util.concurrent.CountDownLatch(1).await(5, TimeUnit.SECONDS));
            } catch (InterruptedException expected) {
                // A user callback may consume the flag, but it cannot clear the run's cancellation.
            }
            return CheckResult.pass();
        }).check("later", response -> {
            callbacks.incrementAndGet();
            return CheckResult.pass();
        });
        var step = request.asJson((failure, draft) -> callbacks.incrementAndGet());
        var settings = new RunSettings("cancel", 1, 1, io.blaster.core.run.plan.IterationPolicy.ONCE,
                Duration.ofSeconds(1));
        var result = new Runner().start(new RunPlan(List.of(new ScenarioPlan("cancel", user -> step)), settings))
                .outcome().toCompletableFuture().get(8, TimeUnit.SECONDS);

        var failure = result.actions().getFirst().outcome().failure();
        assertEquals("VU_DEADLINE", failure.reason());
        assertEquals(Failure.Phase.CHECK, failure.phase());
        assertEquals("deadline", failure.check().name());
        assertEquals(0, callbacks.get());
    }
}
