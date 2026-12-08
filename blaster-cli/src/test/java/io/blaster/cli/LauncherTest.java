package io.blaster.cli;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import io.blaster.bootstrap.Bootstrap;
import io.blaster.config.ScenarioRegistry;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.spi.ProviderCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class LauncherTest {
    @TempDir Path temp;

    @Test
    void validatesThroughPreflightWithoutExecutingTheScenario() throws Exception {
        var launcher = new Launcher(new ScenarioRegistry(List.of(new ScenarioPlan("work", user -> fail()))),
                new Bootstrap(new Runner(), ProviderCatalog.of()));
        var path = Files.writeString(temp.resolve("launch.yaml"), """
                schemaVersion: 1
                maxActiveUsers: 1
                scenarios:
                  - name: orders
                    scenario: work
                    model: {type: closed, vus: 1, duration: 10ms}
                """);
        var output = invoke(launcher, "validate", path.toString());
        assertEquals(0, output.code());
        assertTrue(output.out().contains("Configuration valid: orders"));
        var invalid = Files.writeString(path, Files.readString(path).replace("scenario: work", "scenario: missing"));
        var rejected = invoke(launcher, "validate", invalid.toString());
        assertEquals(2, rejected.code());
        assertTrue(rejected.err().contains("/scenarios/0/scenario"));
        var rejectedRun = invoke(launcher, "run", invalid.toString());
        assertEquals(rejected, rejectedRun);
    }

    private static Output invoke(Launcher launcher, String... args) {
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        var code = launcher.execute(args, new PrintStream(out), new PrintStream(err));
        return new Output(code, out.toString(), err.toString());
    }

    private record Output(int code, String out, String err) {}
}
