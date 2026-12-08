package io.blaster.cli;

import java.io.PrintStream;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Objects;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.config.ConfigException;
import io.blaster.config.RunConfiguration;
import io.blaster.config.ScenarioRegistry;

/** Application entry point backed by the same preparation path as Java runs. */
public final class Launcher {
    private final ScenarioRegistry scenarios;
    private final Bootstrap bootstrap;

    public Launcher(ScenarioRegistry scenarios, Bootstrap bootstrap) {
        this.scenarios = Objects.requireNonNull(scenarios, "scenarios");
        this.bootstrap = Objects.requireNonNull(bootstrap, "bootstrap");
    }

    public int execute(String[] args, PrintStream out, PrintStream err) {
        if (args.length != 2 || !args[0].equals("validate")) {
            err.println("Usage: blaster validate <yaml>");
            return 2;
        }
        try {
            var prepared = RunConfiguration.prepare(Path.of(args[1]), scenarios, bootstrap);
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
}
