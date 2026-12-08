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

            int requests = server.requests().size();
            Files.writeString(yaml, Files.readString(yaml).replace("  orders: {", "  unrelated: {"));
            var invalid = launch(installation, outside, "validate", yaml);
            assertEquals(2, invalid.exit(), invalid.output());
            assertTrue(invalid.output().contains("/clients/orders: Missing required client 'orders'"));
            assertEquals(invalid, launch(installation, outside, "run", yaml));
            assertEquals(requests, server.requests().size());
        }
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
        var log = Files.createTempFile(cwd, mode, ".log");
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
