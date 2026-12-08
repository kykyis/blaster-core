package io.blaster.example.http;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.bootstrap.ClientSpec;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.result.ConsoleReport;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.http.client.HttpClient;
import io.blaster.http.client.HttpClientSettings;
import jdk.jfr.Configuration;
import jdk.jfr.Recording;

public final class OrderProfile {
    static final int USERS = 4;
    static final String CONFIGURATION = "profile";
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(1);
    static final List<String> EVENTS = List.of("jdk.VirtualThreadStart", "jdk.VirtualThreadEnd",
            "jdk.VirtualThreadPinned", "jdk.VirtualThreadSubmitFailed", "jdk.ThreadPark", "jdk.ExecutionSample",
            "jdk.SocketRead", "jdk.SocketWrite");
    private static final Duration WARMUP = Duration.ofSeconds(5);
    private static final Duration MEASUREMENT = Duration.ofSeconds(15);

    private OrderProfile() {}

    public static void main(String[] args) throws Exception {
        var result = capture(Path.of(args[0]), WARMUP, MEASUREMENT);
        System.out.print(ConsoleReport.format(result.measured()));
        System.out.println("JFR artifacts: " + result.directory());
    }

    static Capture capture(Path directory, Duration warmupDuration, Duration measurementDuration) throws Exception {
        try (var server = new OrderServer(OrderServer.Mode.SUCCESS, false)) {
            var client = OrderScenario.client(server.baseUrl(), REQUEST_TIMEOUT);
            var warmup = run(client, warmupDuration);
            try (var recording = new Recording(Configuration.getConfiguration(CONFIGURATION))) {
                recording.setName("Blaster order scenario");
                EVENTS.forEach(recording::enable);
                recording.start();
                var measured = run(client, measurementDuration);
                recording.stop();

                var destination = Files.createDirectories(directory.resolve(measured.runId().toString()));
                recording.dump(destination.resolve("profile.jfr"));
                return new Capture(warmup, measured, destination);
            }
        }
    }

    private static RunOutcome run(ClientSpec<HttpClient, HttpClientSettings> client, Duration window) throws Exception {
        var policy = new IterationPolicy(Long.MAX_VALUE, window);
        var settings = new RunSettings(OrderScenario.NAME, USERS, USERS, policy);
        var plan = new RunPlan(List.of(OrderScenario.plan(id -> {})), settings);
        var handle = new Bootstrap().start(plan, List.of(client));
        var outcomeStage = handle.outcome().toCompletableFuture();
        var cleanup = handle.cleanup().toCompletableFuture();
        RunOutcome outcome;
        try {
            outcome = outcomeStage.get(window.plusSeconds(30).toMillis(), TimeUnit.MILLISECONDS);
        } finally {
            if (!outcomeStage.isDone()) {
                handle.stop();
            }
            cleanup.get(15, TimeUnit.SECONDS);
        }
        if (outcome.status() != RunOutcome.Status.COMPLETED || outcome.window() != RunOutcome.Window.COMPLETE
                || outcome.users().size() != USERS) {
            throw new IllegalStateException("Profile run did not complete: " + outcome.status());
        }
        return outcome;
    }

    record Capture(RunOutcome warmup, RunOutcome measured, Path directory) {}
}
