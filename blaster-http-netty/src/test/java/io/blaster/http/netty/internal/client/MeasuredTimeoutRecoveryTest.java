package io.blaster.http.netty.internal.client;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.ConsoleReport;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.http.client.HttpClient;
import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.NettyHttpTransport;
import io.blaster.http.transport.ExchangeContext;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MeasuredTimeoutRecoveryTest {
    @Test
    void reportsOneAttemptAndOneSuccessfulOutcomeAfterRecoveringAReadTimeout() throws Exception {
        var time = new AtomicLong();
        var timeout = Duration.ofSeconds(4);
        var settings = new NettyHttpSettings(Duration.ofSeconds(1), timeout, 1, 0);
        try (var transport = new NettyHttpTransport(settings); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var client = new HttpClient((request, context) -> transport.exchange(request,
                    new ExchangeContext(context.remainingBudget(), time::get, context.attempts())));
            var scenario = new ScenarioPlan("orders", context -> client.get(Loopback.uri(server, "/orders"))
                    .named("createOrder").send().extract().jsonPointer("/orderId", String.class)
                    .onFailure((failure, draft) -> {
                        assertEquals("TIMEOUT", failure.reason());
                        assertNull(failure.rawResponse());
                        draft.setValue("fallback-order");
                    }));
            var handle = new Runner().start(new RunPlan(List.of(scenario), new RunSettings("orders", 1)));
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                assertEquals("GET /orders HTTP/1.1", Loopback.request(socket).getFirst());
                time.set(timeout.toNanos());
                Loopback.send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}");
                var outcome = handle.outcome().toCompletableFuture().get(5, TimeUnit.SECONDS);
                var row = outcome.httpMetrics().actions().get("createOrder");
                assertEquals(RunOutcome.Status.COMPLETED, outcome.status());
                assertEquals(1, row.started());
                assertEquals(1, row.attempts());
                assertEquals(1, row.completed());
                assertEquals(1, row.successes());
                assertEquals(0, row.errors());
                assertEquals(1, row.latency().count());
                assertTrue(row.reasons().isEmpty());
                assertTrue(ConsoleReport.format(outcome)
                        .contains("ACTION \"createOrder\" started=1 completed=1 attempts=1 successes=1"));
                handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
        }
    }
}
