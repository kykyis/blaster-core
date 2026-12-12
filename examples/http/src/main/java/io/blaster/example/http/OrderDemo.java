package io.blaster.example.http;

import java.io.PrintStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.core.run.result.ConsoleReport;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.example.http.OrderServer.Mode;
import io.blaster.example.http.OrderServer.Request;

public final class OrderDemo {
    private static final Map<String, Mode> MODES = Map.of("success", Mode.SUCCESS,
            "missing-field", Mode.MISSING_FIELD, "timeout-recovery", Mode.TIMEOUT_RECOVERY);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration USER_TIMEOUT = Duration.ofSeconds(5);

    private OrderDemo() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        var mode = args.length == 1 ? MODES.get(args[0]) : null;
        if (mode == null) {
            err.println("Usage: OrderDemo <success|missing-field|timeout-recovery>");
            return 2;
        }

        try (var server = new OrderServer(mode)) {
            var handle = OrderScenario.start(new Bootstrap(), server.baseUrl(), REQUEST_TIMEOUT, USER_TIMEOUT, id -> {
            });
            try {
                var outcome = handle.outcome().toCompletableFuture().get(15, TimeUnit.SECONDS);
                handle.cleanup().toCompletableFuture().get(10, TimeUnit.SECONDS);
                var requests = server.requests();
                out.print(ConsoleReport.format(outcome));
                requests.forEach(request -> out.println(request.method() + " " + request.path()));

                if (matches(mode, outcome, requests)) {
                    return 0;
                }
                err.println("The order demo produced an unexpected outcome");
                return 1;
            } finally {
                if (!handle.cleanup().toCompletableFuture().isDone()) {
                    handle.stop();
                    server.releaseCreate();
                    handle.cleanup().toCompletableFuture().get(15, TimeUnit.SECONDS);
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            err.println("The order demo was interrupted");
            return 1;
        } catch (Exception failure) {
            err.println("The order demo failed: " + failure);
            return 1;
        }
    }

    private static boolean matches(Mode mode, RunOutcome outcome, List<Request> requests) {
        if (outcome.status() != RunOutcome.Status.COMPLETED || outcome.window() != RunOutcome.Window.COMPLETE) {
            return false;
        }
        var metrics = outcome.httpMetrics();
        var total = metrics.total();
        var create = new Request("POST", "/orders");
        if (mode == Mode.MISSING_FIELD) {
            return requests.equals(List.of(create))
                    && metrics.actions().keySet().equals(java.util.Set.of("createOrder"))
                    && total.started() == 1 && total.attempts() == 1 && total.completed() == 1
                    && total.errors() == 1 && total.reasons().equals(Map.of("CANNOT_EXTRACT_DATA", 1L));
        }
        var orderId = mode == Mode.SUCCESS ? OrderServer.DEMO_ORDER : OrderServer.FALLBACK_ORDER;
        return requests.equals(List.of(create, new Request("POST", OrderServer.confirmationPath(orderId))))
                && total.started() == 2 && total.attempts() == 2 && total.completed() == 2 && total.successes() == 2;
    }
}
