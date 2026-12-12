package io.blaster.example.http;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.core.run.RunHandle;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.HistorySettings;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.http.response.JsonExtraction;
import io.blaster.http.response.ResponseException;
import io.blaster.spi.ProviderCatalog;

import org.junit.jupiter.api.Test;

import static io.blaster.example.http.OrderServer.Mode.SUCCESS;
import static org.junit.jupiter.api.Assertions.*;

class OrderScenarioTest {
    @Test
    void createsAndConfirmsAnOrderThroughThePackagedProvider() throws Exception {
        try (var server = new OrderServer(SUCCESS)) {
            var confirmations = new ArrayList<String>();
            var outcome = await(start(server, confirmations::add));

            assertEquals(RunOutcome.Status.COMPLETED, outcome.status());
            assertEquals(List.of("demo-order"), confirmations);
            assertEquals(List.of(new OrderServer.Request("POST", "/orders"),
                    new OrderServer.Request("POST", "/orders/demo-order/confirm")), server.requests());
            var metrics = outcome.httpMetrics();
            assertEquals(2, metrics.total().attempts());
            assertEquals(2, metrics.total().completed());
            assertEquals(2, metrics.total().successes());

            for (var name : List.of("createOrder", "confirmOrder")) {
                var row = metrics.actions().get(name);
                assertEquals(1, row.started());
                assertEquals(1, row.attempts());
                assertEquals(1, row.completed());
                assertEquals(1, row.successes());
            }
        }
    }

    @Test
    void stopsOnMissingOrderIdBeforeBuildingTheConfirmation() throws Exception {
        try (var server = new OrderServer(OrderServer.Mode.MISSING_FIELD)) {
            var plan = new RunPlan(List.of(OrderScenario.plan(id -> fail("Confirmation factory was called"))),
                    new RunSettings(OrderScenario.NAME, 1).withHistory(HistorySettings.debug(2, 1)));
            var bootstrap = new Bootstrap(new Runner(), ProviderCatalog.discover(getClass().getClassLoader()));
            var outcome = await(
                    bootstrap.start(plan, List.of(OrderScenario.client(server.baseUrl(), Duration.ofSeconds(2)))));

            assertEquals(RunOutcome.Status.COMPLETED, outcome.status());
            assertEquals(List.of(new OrderServer.Request("POST", "/orders")), server.requests());
            var metrics = outcome.httpMetrics();
            assertEquals(1, metrics.total().attempts());
            assertEquals(1, metrics.total().completed());
            assertEquals(1, metrics.total().errors());
            assertFalse(metrics.actions().containsKey("confirmOrder"));
            var failure = outcome.actions().getFirst().outcome().failure();
            assertEquals("CANNOT_EXTRACT_DATA", failure.reason());
            var cause = assertInstanceOf(ResponseException.class, failure.cause());
            assertEquals(JsonExtraction.DetailReason.MISSING, cause.extractionDetail().reason());
        }
    }

    private static RunHandle start(OrderServer server, Consumer<String> onConfirm) throws Exception {
        return OrderScenario.start(new Bootstrap(), server.baseUrl(), Duration.ofSeconds(2), Duration.ofSeconds(5),
                onConfirm);
    }

    private static RunOutcome await(RunHandle handle) throws Exception {
        var outcome = handle.outcome().toCompletableFuture().get(8, TimeUnit.SECONDS);
        handle.cleanup().toCompletableFuture().get(5, TimeUnit.SECONDS);
        return outcome;
    }
}
