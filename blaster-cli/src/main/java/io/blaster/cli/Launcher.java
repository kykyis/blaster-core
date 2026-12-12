package io.blaster.cli;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.config.ConfigException;
import io.blaster.config.PoolOverride;
import io.blaster.config.RunConfiguration;
import io.blaster.config.ScenarioRegistry;
import io.blaster.core.run.RunHandle;

/** Application entry point backed by the same preparation path as Java runs. */
public final class Launcher {
    private static final Duration SHUTDOWN_BUDGET = Duration.ofSeconds(12);
    private final ScenarioRegistry scenarios;
    private final Bootstrap bootstrap;
    private final Function<String, String> environment;
    private final List<PoolOverride> poolOverrides;

    public Launcher(ScenarioRegistry scenarios, Bootstrap bootstrap) {
        this(scenarios, bootstrap, System::getenv);
    }

    public Launcher(ScenarioRegistry scenarios, Bootstrap bootstrap, List<PoolOverride> poolOverrides) {
        this(scenarios, bootstrap, System::getenv, poolOverrides);
    }

    Launcher(ScenarioRegistry scenarios, Bootstrap bootstrap, Function<String, String> environment) {
        this(scenarios, bootstrap, environment, List.of());
    }

    private Launcher(ScenarioRegistry scenarios, Bootstrap bootstrap, Function<String, String> environment,
            List<PoolOverride> poolOverrides) {
        this.poolOverrides = List.copyOf(poolOverrides);
        this.scenarios = Objects.requireNonNull(scenarios, "scenarios");
        this.bootstrap = Objects.requireNonNull(bootstrap, "bootstrap");
        this.environment = Objects.requireNonNull(environment, "environment");
    }

    public int execute(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 2 && args[0].equals("init")) {
            return init(args[1], out, err);
        }
        if (args.length == 4 && args[0].equals("stop") && args[2].equals("--state-dir")) {
            return stop(args[1], args[3], out, err);
        }
        boolean validate = args.length == 2 && args[0].equals("validate");
        boolean run = args.length >= 2 && args[0].equals("run")
                && (args.length == 2 || args.length == 4 && args[2].equals("--state-dir"));
        if (!validate && !run) {
            err.println("""
                    Usage: blaster validate <yaml>
                           blaster run <yaml> [--state-dir <dir>]
                           blaster init <project-dir>
                           blaster stop <run-id> --state-dir <dir>""");
            return 2;
        }
        try {
            var prepared = RunConfiguration.prepare(Path.of(args[1]), scenarios, bootstrap, environment,
                    Map.of(), poolOverrides);
            if (run) {
                return run(prepared, args.length == 4 ? Path.of(args[3]) : null, out, err);
            }
            prepared.plan().excludedScenarios()
                    .forEach((name, reason) -> out.println("Excluded scenario " + name + " (" + reason + ")"));
            out.println("Configuration valid: " + prepared.plan().settings().scenarioId());
            return 0;
        } catch (ConfigException invalid) {
            err.println(invalid.getMessage());
            return invalid.kind() == ConfigException.Kind.PREFLIGHT ? 3 : 2;
        } catch (InvalidPathException invalid) {
            err.println(invalid.getMessage());
            return 2;
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            err.println("Cannot prepare the run: " + failure.getClass().getName());
            return 3;
        }
    }

    private static int init(String destination, PrintStream out, PrintStream err) {
        try {
            var project = Path.of(destination).toAbsolutePath().normalize();
            StarterProject.create(project);
            out.println("Created Blaster project: " + project);
            return 0;
        } catch (FileAlreadyExistsException | InvalidPathException conflict) {
            err.println("Cannot create project: " + conflict.getMessage());
            return 2;
        } catch (IOException failure) {
            err.println("Cannot create project: " + failure.getMessage());
            return 3;
        }
    }

    private static int stop(String value, String stateDir, PrintStream out, PrintStream err) {
        try {
            var id = UUID.fromString(value);
            if (!id.toString().equalsIgnoreCase(value)) {
                throw new IllegalArgumentException("Expected a complete UUID");
            }
            if (!RunState.requestStop(Path.of(stateDir), id)) {
                err.println("No active run: " + id);
                return 2;
            }
            out.println("Stop requested: " + id);
            return 0;
        } catch (IllegalArgumentException invalid) {
            err.println("Invalid stop arguments: " + invalid.getMessage());
            return 2;
        } catch (IOException failure) {
            err.println("Cannot request stop: " + failure.getMessage());
            return 3;
        }
    }

    private static RunState openRunState(Path stateDir) {
        if (stateDir == null) {
            return null;
        }
        try {
            return new RunState(stateDir);
        } catch (IOException failure) {
            throw new StateFailure(failure);
        }
    }

    private static final class StateFailure extends UncheckedIOException {
        private StateFailure(IOException failure) {
            super(failure);
        }
    }

    private static void publishRun(RunHandle run, RunState state, RunShutdown shutdown, PrintStream out) {
        if (state != null) {
            try {
                state.register(run.runId(), shutdown::requestStop);
            } catch (IOException failure) {
                throw new StateFailure(failure);
            }

            out.println("Run ID: " + run.runId());
            out.flush();
        }

        shutdown.publish(run);
    }

    private int run(Bootstrap.PreparedRun prepared, Path stateDir, PrintStream out, PrintStream err) {
        var shutdown = new RunShutdown(out, err);
        var stateClosed = stateDir == null ? null : new CompletableFuture<Void>();
        var hook = new Thread(() -> shutdown.shutdown(SHUTDOWN_BUDGET, stateClosed), "blaster-shutdown");
        var runtime = Runtime.getRuntime();
        runtime.addShutdownHook(hook);
        try (var state = openRunState(stateDir)) {
            var handle = prepared.start(run -> publishRun(run, state, shutdown, out));

            var outcome = handle.outcome().toCompletableFuture().join();
            shutdown.report(outcome);

            var cleanup = handle.cleanup().toCompletableFuture();
            if (outcome.pendingStage() == null || cleanup.isDone()) {
                cleanup.join();
            }
            return switch (outcome.status()) {
                case COMPLETED -> 0;
                case FAILED, ABORTED -> 3;
                case STOPPED -> 5;
                case STOP_INCOMPLETE -> 6;
            };
        } catch (StateFailure failure) {
            shutdown.startFailed(failure);
            err.println("Run state failed: " + failure.getCause().getMessage());
            return 3;
        } catch (Exception | LinkageError failure) {
            shutdown.startFailed(failure);
            err.println("Run failed: " + failure.getClass().getSimpleName());
            return 3;
        } finally {
            if (stateClosed != null) {
                stateClosed.complete(null);
            }
            try {
                runtime.removeShutdownHook(hook);
            } catch (IllegalStateException shuttingDown) {
                // A concurrent JVM shutdown owns the hook now.
            }
        }
    }
}
