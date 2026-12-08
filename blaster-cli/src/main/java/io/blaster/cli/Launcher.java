package io.blaster.cli;

import java.io.PrintStream;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Objects;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.config.ConfigException;
import io.blaster.config.RunConfiguration;
import io.blaster.config.ScenarioRegistry;
import io.blaster.core.run.result.ConsoleReport;

/** Application entry point backed by the same preparation path as Java runs. */
public final class Launcher {
    private final ScenarioRegistry scenarios;
    private final Bootstrap bootstrap;

    public Launcher(ScenarioRegistry scenarios, Bootstrap bootstrap) {
        this.scenarios = Objects.requireNonNull(scenarios, "scenarios");
        this.bootstrap = Objects.requireNonNull(bootstrap, "bootstrap");
    }

    public int execute(String[] args, PrintStream out, PrintStream err) {
        if (args.length != 2 || !(args[0].equals("validate") || args[0].equals("run"))) {
            err.println("Usage: blaster <validate|run> <yaml>");
            return 2;
        }
        try {
            var prepared = RunConfiguration.prepare(Path.of(args[1]), scenarios, bootstrap);
            if (args[0].equals("run")) {
                return run(prepared, out, err);
            }
            out.println("Configuration valid: " + prepared.plan().settings().scenarioId());
            return 0;
        } catch (ConfigException | InvalidPathException invalid) {
            err.println(invalid.getMessage());
            return 2;
        } catch (RuntimeException failure) {
            err.println("Cannot prepare the run: " + failure);
            return 3;
        }
    }

    private int run(Bootstrap.PreparedRun prepared, PrintStream out, PrintStream err) {
        try {
            var handle = prepared.start();
            var outcome = handle.outcome().toCompletableFuture().join();
            var cleanup = handle.cleanup().toCompletableFuture();
            if (outcome.pendingStage() == null || cleanup.isDone()) {
                cleanup.join();
            }
            out.print(ConsoleReport.format(outcome));
            if (outcome.failure() != null) {
                err.println("Run failure: " + outcome.failure().reason() + " (" + outcome.failure().phase() + ")");
            }
            return switch (outcome.status()) {
                case COMPLETED -> 0;
                case FAILED, ABORTED -> 3;
                case STOPPED -> 5;
                case STOP_INCOMPLETE -> 6;
            };
        } catch (Exception failure) {
            err.println("Run failed: " + failure);
            return 3;
        }
    }
}
