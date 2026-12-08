package io.blaster.example.http;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import java.util.zip.ZipInputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class StandaloneCliTest {
    @Test
    void runsFromTheUnpackedDistributionOutsideTheSourceTree(@TempDir Path temp) throws Exception {
        var installation = unpack(Path.of(System.getProperty("blaster.cli.archive")), temp.resolve("installation"));
        var outside = Files.createDirectory(temp.resolve("outside"));
        try (var jar = new JarFile(installation.resolve("lib/blaster-http-netty.jar").toFile())) {
            assertNotNull(jar.getJarEntry("META-INF/services/io.blaster.spi.ProtocolProvider"));
        }
        assertTrue(Files.isRegularFile(installation.resolve("bin/blaster")));
        assertTrue(Files.isRegularFile(installation.resolve("bin/blaster.bat")));

        try (var server = new OrderServer(OrderServer.Mode.SUCCESS)) {
            var yaml = OrderCliTest.config(outside, server);
            var validation = launch(installation, outside, "validate", yaml);
            assertEquals(0, validation.exit(), validation.output());
            assertTrue(validation.output().contains("Configuration valid: orders"));
            assertTrue(server.requests().isEmpty());

            var run = launch(installation, outside, "run", yaml);
            assertEquals(0, run.exit(), run.output());
            assertTrue(run.output().contains("Run status=COMPLETED"), run.output());
            assertTrue(server.requests().contains(new OrderServer.Request("POST", "/orders/demo-order/confirm")));

            var closedYaml = Files.readString(yaml);
            var openYaml = closedYaml.replace("type: closed, vus: 1", "type: open, usersPerSecond: 4.0");
            Files.writeString(yaml, openYaml);
            assertEquals(0, launch(installation, outside, "validate", yaml).exit());
            int beforeOpen = server.requests().size();
            var open = launch(installation, outside, "run", yaml);
            assertEquals(0, open.exit(), open.output());
            assertTrue(open.output().contains("Run status=COMPLETED"), open.output());
            assertTrue(open.output().contains("OPEN planned=3 due=3"), open.output());
            assertTrue(open.output().contains("scheduled_to_iteration_end samples="), open.output());
            int actualRequests = server.requests().size() - beforeOpen;
            assertTrue(actualRequests > 0, open.output());
            assertTrue(open.output().lines().anyMatch(line -> line.startsWith("TOTAL ")
                    && line.contains("attempts=" + actualRequests + " successes=" + actualRequests + " ")), open.output());
            Files.writeString(yaml, closedYaml);

            int requests = server.requests().size();
            var validYaml = Files.readString(yaml);
            Files.writeString(yaml, validYaml.replace("  orders: {", "  unrelated: {"));
            var invalid = launch(installation, outside, "validate", yaml);
            assertEquals(2, invalid.exit(), invalid.output());
            assertTrue(invalid.output().contains("/clients/orders: Missing required client 'orders'"));
            assertEquals(invalid, launch(installation, outside, "run", yaml));
            var anchor = validYaml.replace("maxActiveUsers: 1", "maxActiveUsers: &cap 1");
            var scalarAlias = anchor.replace("vus: 1", "vus: *cap");
            var collectionAlias = validYaml.replace("model: {", "model: &closed {")
                    .replace("  orders: {protocol:", "  extra: *closed\n  orders: {protocol:");
            assertInvalidYaml(installation, outside, yaml, anchor, "anchors");
            assertInvalidYaml(installation, outside, yaml, scalarAlias, "aliases");
            assertInvalidYaml(installation, outside, yaml, collectionAlias, "aliases");
            assertEquals(requests, server.requests().size());
        }
    }

    @Test
    void initializesAndRunsAnOfflineStarterFromTheInstalledLauncher(@TempDir Path temp) throws Exception {
        var installation = unpack(Path.of(System.getProperty("blaster.cli.archive")), temp.resolve("installation"));
        var home = temp.resolve("starter project");
        var init = launch(installation, temp, "init", home);
        assertEquals(0, init.exit(), init.output());
        var yaml = Files.readString(home.resolve("run.yaml"));
        var again = launch(installation, temp, "init", home);
        assertEquals(2, again.exit(), again.output());
        assertEquals(yaml, Files.readString(home.resolve("run.yaml")));
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        var command = new ArrayList<>(windows ? List.of("cmd.exe", "/d", "/c", "call", "build.bat")
                : List.of("sh", "build.sh"));
        for (var mode : List.of("validate", "run")) {
            var args = new ArrayList<>(command);
            args.addAll(List.of(mode, "run.yaml"));
            var result = launchProcess(args, home);
            assertEquals(0, result.exit(), result.output());
            assertTrue(result.output().contains(mode.equals("validate") ? "Configuration valid: starter"
                    : "Run status=COMPLETED"), result.output());
        }
    }

    private static void assertInvalidYaml(Path installation, Path outside, Path yaml, String document,
                                          String feature) throws Exception {
        Files.writeString(yaml, document);
        var invalid = launch(installation, outside, "validate", yaml);
        assertEquals(2, invalid.exit(), invalid.output());
        assertTrue(invalid.output().contains("YAML " + feature + " are unsupported"), invalid.output());
    }

    private static Path unpack(Path archive, Path directory) throws Exception {
        Files.createDirectory(directory);
        try (var zip = new ZipInputStream(Files.newInputStream(archive))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                var target = directory.resolve(entry.getName()).normalize();
                assertTrue(target.startsWith(directory), "Unexpected archive entry");
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(zip, target);
                }
            }
        }
        try (var contents = Files.list(directory)) {
            return contents.findFirst().orElseThrow();
        }
    }

    private static Result launch(Path home, Path cwd, String mode, Path config) throws Exception {
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        var command = new ArrayList<>(windows ? List.of("cmd.exe", "/d", "/c", "call") : List.of("sh"));
        command.add(home.resolve(windows ? "bin/blaster.bat" : "bin/blaster").toString());
        command.add(mode);
        command.add(config.toString());
        return launchProcess(command, cwd);
    }

    private static Result launchProcess(List<String> command, Path cwd) throws Exception {
        var log = Files.createTempFile(cwd, "blaster", ".log");
        var builder = new ProcessBuilder(command).directory(cwd.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        builder.environment().put("JAVA_HOME", System.getProperty("java.home"));
        var process = builder.start();
        try {
            assertTrue(process.waitFor(25, TimeUnit.SECONDS), "Standalone command did not exit");
            return new Result(process.exitValue(), Files.readString(log));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private record Result(int exit, String output) {}
}
