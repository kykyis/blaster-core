package io.blaster.example.http;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.bootstrap.ClientSpec;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.result.ConsoleReport;
import io.blaster.core.run.result.HttpActionCounts;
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

    private OrderProfile() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            throw new IllegalArgumentException("Expected the profile directory, Git commit and Netty version");
        }
        var result = capture(Path.of(args[0]), WARMUP, MEASUREMENT, new Provenance(args[1], args[2]));
        System.out.print(Files.readString(result.directory().resolve("console.txt")));
        System.out.println("JFR artifacts: " + result.directory());
    }

    static Capture capture(Path directory, Duration warmupDuration, Duration measurementDuration,
            Provenance provenance) throws Exception {
        return capture(directory, warmupDuration, measurementDuration, provenance, OrderServer.Mode.SUCCESS);
    }

    static Capture capture(Path directory, Duration warmupDuration, Duration measurementDuration,
            Provenance provenance, OrderServer.Mode mode) throws Exception {
        try (var server = new OrderServer(mode, false)) {
            var client = OrderScenario.client(server.baseUrl(), REQUEST_TIMEOUT);
            var warmup = run(client, warmupDuration, "Warmup");

            try (var recording = new Recording(Configuration.getConfiguration(CONFIGURATION))) {
                recording.setName("Blaster order scenario");
                EVENTS.forEach(recording::enable);
                recording.start();
                var measured = run(client, measurementDuration, "Measurement");
                recording.stop();

                var destination = Files.createDirectories(directory.resolve(measured.runId().toString()));
                recording.dump(destination.resolve("profile.jfr"));
                Files.writeString(destination.resolve("console.txt"), ConsoleReport.format(measured));
                var parameters = provenance.parameters(warmupDuration, measurementDuration, warmup, measured,
                        client.settings(), recording.getSettings());
                try (var writer = Files.newBufferedWriter(destination.resolve("run.properties"))) {
                    parameters.store(writer, "Blaster JFR baseline");
                }
                return new Capture(warmup, measured, destination);
            }
        }
    }

    private static RunOutcome run(ClientSpec<HttpClient, HttpClientSettings> client, Duration window, String phase)
            throws Exception {
        var policy = new IterationPolicy(Long.MAX_VALUE, window);
        var settings = new RunSettings(OrderScenario.NAME, USERS, USERS, policy);
        var plan = new RunPlan(List.of(OrderScenario.plan(id -> {
        })), settings);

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
            throw new IllegalStateException(phase + " did not complete: " + outcome.status());
        }

        var iterations = outcome.iterationCounts();
        var counts = outcome.httpMetrics();
        long succeeded = iterations.succeeded();
        if (succeeded == 0 || iterations.failed() != 0 || iterations.cancelled() != 0
                || counts.total().errors() != 0 || counts.total().cancelled() != 0 || counts.total().unfinished() != 0
                || counts.total().attempts() != 2 * succeeded
                || !successfulRow(counts.actions().get("createOrder"), succeeded)
                || !successfulRow(counts.actions().get("confirmOrder"), succeeded)) {
            throw new IllegalStateException(phase + " failed the order scenario acceptance check:\n"
                    + ConsoleReport.format(outcome));
        }

        return outcome;
    }

    private static boolean successfulRow(HttpActionCounts row, long iterations) {
        return row != null && row.successes() == iterations && row.attempts() == iterations;
    }

    record Capture(RunOutcome warmup, RunOutcome measured, Path directory) {
    }

    record Provenance(String commit, String nettyVersion) {
        Properties parameters(Duration warmupDuration, Duration measurementDuration, RunOutcome warmup,
                RunOutcome measured, HttpClientSettings client, Map<String, String> recordingSettings) {
            var parameters = new Properties();
            parameters.setProperty("command", "./gradlew :examples:http:profile");
            parameters.setProperty("git.commit", commit);
            parameters.setProperty("netty.version", nettyVersion);

            for (var key : List.of("java.vendor", "java.version", "java.runtime.version", "java.vm.name",
                    "java.vm.version", "os.name", "os.version", "os.arch")) {
                parameters.setProperty(key, System.getProperty(key));
            }
            parameters.setProperty("jvm.availableProcessors",
                    Integer.toString(Runtime.getRuntime().availableProcessors()));

            var arguments = ManagementFactory.getRuntimeMXBean().getInputArguments();
            parameters.setProperty("jvm.arguments.count", Integer.toString(arguments.size()));
            for (int i = 0; i < arguments.size(); i++) {
                parameters.setProperty("jvm.argument." + i, arguments.get(i));
            }

            parameters.setProperty("run.id", measured.runId().toString());
            parameters.setProperty("warmup.run.id", warmup.runId().toString());
            parameters.setProperty("run.mode", "success");
            parameters.setProperty("run.users", Integer.toString(USERS));
            parameters.setProperty("run.maxActiveUsers", Integer.toString(USERS));
            parameters.setProperty("run.maxIterations", Long.toString(Long.MAX_VALUE));

            parameters.setProperty("run.vuTimeout", "none");
            parameters.setProperty("warmup.admissionWindow", warmupDuration.toString());
            parameters.setProperty("run.admissionWindow", measurementDuration.toString());
            parameters.setProperty("run.measuredWindow",
                    measured.httpMetrics().windowDuration().orElseThrow().toString());

            parameters.setProperty("server.topology", "loopback, same JVM");
            parameters.setProperty("server.platformThreads", Integer.toString(OrderServer.WORKERS));
            parameters.setProperty("server.requestJournal", "false");
            parameters.setProperty("http.protocol", "HTTP/1.1");
            parameters.setProperty("http.keepAlive", "true");
            parameters.setProperty("http.maxConnectionsPerOrigin", Integer.toString(client.maxConnectionsPerOrigin()));
            parameters.setProperty("http.maxPendingAcquiresPerOrigin",
                    Integer.toString(client.maxPendingAcquiresPerOrigin()));

            parameters.setProperty("http.requestTimeout", client.requestTimeout().toString());
            parameters.setProperty("http.connectTimeout", client.connectTimeout().toString());
            parameters.setProperty("jfr.configuration", CONFIGURATION);
            parameters.setProperty("jfr.explicitEvents", String.join(",", EVENTS));

            recordingSettings.forEach((key, value) -> parameters.setProperty("jfr.setting." + key, value));
            return parameters;
        }
    }
}
