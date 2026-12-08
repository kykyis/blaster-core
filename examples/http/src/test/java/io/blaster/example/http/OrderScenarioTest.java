package io.blaster.example.http;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.core.run.RunHandle;
import io.blaster.core.run.result.RunOutcome;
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
