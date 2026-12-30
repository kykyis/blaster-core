package io.blaster.example.http;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class StandaloneCliTest {
    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    private static final Pattern RUN_ID = Pattern.compile("^Run ID: ([0-9a-f-]{36})$", Pattern.MULTILINE);
    @Test
    void runsFromTheUnpackedDistributionOutsideTheSourceTree(@TempDir Path temp) throws Exception {
        var installation = unpack(Path.of(System.getProperty("blaster.cli.archive")), temp.resolve("installation"));
        var outside = Files.createDirectory(temp.resolve("outside"));
        verifyDistribution(installation);

        try (var server = new OrderServer(OrderServer.Mode.SUCCESS)) {
            var yaml = OrderCliTest.config(outside, server);
            var validation = launch(installation, outside, "validate", yaml);
            retain("closed-validate", validation);
            assertEquals(0, validation.exit(), validation.output());
            assertTrue(validation.output().contains("Configuration valid: orders"));
            assertTrue(server.requests().isEmpty());

            var run = launch(installation, outside, "run", yaml);
            retain("closed-run", run);
            assertEquals(0, run.exit(), run.output());
            assertTrue(run.output().contains("Run status=COMPLETED"), run.output());
            assertTrue(server.requests().contains(new OrderServer.Request("POST", "/orders/demo-order/confirm")));

            var closedYaml = Files.readString(yaml);

            var openYaml = closedYaml.replace("type: closed, vus: 1", "type: open, usersPerSecond: 4.0");
            Files.writeString(yaml, openYaml);
            assertEquals(0, launch(installation, outside, "validate", yaml).exit());

            assertOpenRun(installation, outside, yaml, server);
            Files.writeString(yaml, closedYaml);

            assertRejectedConfiguration(installation, outside, yaml, server);
        }
    }

    @Test
    void runsThePackagedProfileAgainstBothNamedClients(@TempDir Path temp) throws Exception {
        var installation = unpack(Path.of(System.getProperty("blaster.cli.archive")), temp.resolve("installation"));
        var outside = Files.createDirectory(temp.resolve("outside"));
        var profile = Files.readString(installation.resolve("examples/http-pair/run.yaml"));

        try (var primary = new OrderServer(OrderServer.Mode.SUCCESS);
                var secondary = new OrderServer(OrderServer.Mode.SUCCESS)) {
            var yaml = Files.writeString(outside.resolve("pair.yaml"),
                    profile.replace("${PRIMARY_URL}", primary.baseUrl().toString())
                            .replace("${SECONDARY_URL}", secondary.baseUrl().toString()));
            var run = launch(installation, outside, "run", yaml);
            retain("named-clients", run);

            assertEquals(0, run.exit(), run.output());
            assertTrue(run.output().contains("Run status=COMPLETED"), run.output());
            var confirm = new OrderServer.Request("POST", "/orders/demo-order/confirm");
            assertTrue(primary.requests().contains(confirm));
            assertTrue(secondary.requests().contains(confirm));
        }
    }

    private static void assertRejectedConfiguration(Path installation, Path outside, Path yaml, OrderServer server)
            throws Exception {
        int requests = server.requests().size();
        var validYaml = Files.readString(yaml);

        Files.writeString(yaml, validYaml.replace("  orders: {", "  unrelated: {"));
        var invalid = launch(installation, outside, "validate", yaml);
        retain("invalid-configuration", invalid);
        assertEquals(2, invalid.exit(), invalid.output());
        assertTrue(invalid.output().contains("/clients/orders: Missing required client 'orders'"));
        assertEquals(invalid, launch(installation, outside, "run", yaml));

        assertUnsupportedYaml(installation, outside, yaml, validYaml);
        assertEquals(requests, server.requests().size());
    }

    @Test
    void initializesAndRunsAnOfflineStarterFromTheInstalledLauncher(@TempDir Path temp) throws Exception {
        var installation = unpack(Path.of(System.getProperty("blaster.cli.archive")), temp.resolve("installation"));
        var home = temp.resolve("starter project");
        var init = launch(installation, temp, "init", home);
        retain("starter-init", init);
        assertEquals(0, init.exit(), init.output());
        var yaml = Files.readString(home.resolve("run.yaml"));
        var again = launch(installation, temp, "init", home);
        assertEquals(2, again.exit(), again.output());
        assertEquals(yaml, Files.readString(home.resolve("run.yaml")));
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        var command = new ArrayList<>(windows
                ? List.of("cmd.exe", "/d", "/c", "call", "build.bat")
                : List.of("sh", "build.sh"));
        for (var mode : List.of("validate", "run")) {
            var args = new ArrayList<>(command);
            args.addAll(List.of(mode, "run.yaml"));
            var result = launchProcess(args, home);
            retain("starter-" + mode, result);
            assertEquals(0, result.exit(), result.output());
            assertTrue(result.output().contains(mode.equals("validate")
                    ? "Configuration valid: starter"
                    : "Run status=COMPLETED"), result.output());
        }
    }

    @Test
    void compilesAndRunsTheSharedStateApplicationFromTheArchive(@TempDir Path temp) throws Exception {
        var application = compileSharedStateApplication(temp);

        var validation = launchProcess(
                sharedStateCommand(application.command(), "validate", application.yaml().toString()),
                application.outside());
        retain("shared-state-validate", validation);
        assertEquals(0, validation.exit(), validation.output());
        assertTrue(validation.output().contains("Configuration valid:"), validation.output());
        assertFalse(validation.output().contains("PRODUCED"), validation.output());

        var run = launchProcess(sharedStateCommand(application.command(), "run", application.yaml().toString()),
                application.outside());
        retain("shared-state-run", run);
        assertEquals(0, run.exit(), run.output());
        assertSharedStateTransfer(run.output());
        assertTrue(run.output().contains("Run status=COMPLETED"), run.output());

        assertSharedStateStop(application);
    }

    private static void assertSharedStateStop(SharedStateApplication application) throws Exception {
        var installation = application.installation();
        var outside = application.outside();
        var example = application.example();
        var command = application.command();
        var yaml = application.yaml();

        var stoppable = outside.resolve("stop.yaml");
        // Resolve the CSV relative to this second YAML file as well.
        Files.copy(example.resolve("orders.csv"), outside.resolve("orders.csv"));
        Files.writeString(stoppable, Files.readString(yaml).replace("duration: 1s", "duration: 20s")
                .replace("duration: 2s", "duration: 20s"));

        var state = outside.resolve("run state");
        var output = acceptanceLog("shared-state-stop-run");
        try (var child = new Child(process(sharedStateCommand(command, "run", stoppable.toString(), "--state-dir",
                state.toString()), outside, output), output)) {
            var id = child.awaitId();
            long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (!sharedStateDrained(child.output()) && child.process().isAlive() && System.nanoTime() - until < 0) {
                Thread.sleep(Duration.ofMillis(20));
            }
            assertTrue(sharedStateDrained(child.output()), child::output);
            assertStop(installation, outside, state, id, 0, "shared-state-stop-command");
            assertStopped(child);
            assertSharedStateTransfer(child.output());
            assertFalse(Files.exists(state.resolve(id.toString())));
        }
    }

    private record SharedStateApplication(Path installation, Path outside, Path example, List<String> command,
            Path yaml) {
    }

    private static SharedStateApplication compileSharedStateApplication(Path temp) throws Exception {
        var installation = unpack(Path.of(System.getProperty("blaster.cli.archive")), temp.resolve("installation"));
        var outside = Files.createDirectory(temp.resolve("outside working directory"));
        var classes = Files.createDirectory(outside.resolve("classes"));
        var example = installation.resolve("examples/shared-state");
        var javaBin = Path.of(System.getProperty("java.home"), "bin");
        var jars = installation.resolve("lib") + java.io.File.separator + "*";

        var compile = launchProcess(List.of(javaBin.resolve(WINDOWS ? "javac.exe" : "javac").toString(),
                "--release", "25", "-cp", jars, "-d", classes.toString(),
                example.resolve("SharedStateApplication.java").toString()), outside);
        retain("shared-state-compile", compile);
        assertEquals(0, compile.exit(), compile.output());

        var command = List.of(javaBin.resolve(WINDOWS ? "java.exe" : "java").toString(), "-cp",
                classes + java.io.File.pathSeparator + jars, "SharedStateApplication");
        var yaml = example.resolve("run.yaml");
        return new SharedStateApplication(installation, outside, example, command, yaml);
    }

    private static boolean sharedStateDrained(String output) {
        return output.contains("CONSUMED 104") && output.contains("SOURCE_EXHAUSTED");
    }

    private static ArrayList<String> sharedStateCommand(List<String> base, String... arguments) {
        var command = new ArrayList<>(base);
        command.addAll(List.of(arguments));
        return command;
    }

    private static void assertSharedStateTransfer(String output) {
        var ids = List.of("101", "102", "103", "104");
        for (var prefix : List.of("PRODUCED ", "CONSUMED ")) {
            assertEquals(ids, output.lines().filter(line -> line.startsWith(prefix))
                    .map(line -> line.substring(prefix.length())).toList(), output);
        }
        assertEquals(1, output.lines().filter(line -> line.equals("SOURCE_EXHAUSTED")).count(), output);
        assertEquals(1, output.lines().filter(line -> line.equals("PRODUCER_TEARDOWN")).count(), output);
        assertEquals(1, output.lines().filter(line -> line.equals("CONSUMER_TEARDOWN")).count(), output);
    }

    @Test
    void runsAPercentJsonProfile(@TempDir Path temp) throws Exception {
        var installation = unpack(Path.of(System.getProperty("blaster.cli.archive")), temp.resolve("installation"));
        var outside = Files.createDirectory(temp.resolve("working directory"));
        writePercentProfile(temp);

        try (var server = new OrderServer(OrderServer.Mode.SUCCESS)) {
            var yaml = externalConfig(temp, server, 4);
            var validation = launch(installation, outside, "validate", yaml);
            retain("percent-validate", validation);
            assertEquals(0, validation.exit(), validation.output());
            assertTrue(server.requests().isEmpty());

            var result = launch(installation, outside, "run", yaml);
            retain("percent-run", result);
            assertEquals(0, result.exit(), result.output());
            assertTrue(result.output().contains("OPEN planned=9 due=9"), result.output());
            assertTrue(result.output().contains("SCENARIO \"primary\" mode=open"), result.output());
            assertTrue(result.output().contains("SCENARIO \"secondary\" mode=open"), result.output());
            assertHttpAttempts(result, server);
        }
    }

    @Test
    void reportsCapacityDropsForAPercentJsonProfile(@TempDir Path temp) throws Exception {
        var installation = unpack(Path.of(System.getProperty("blaster.cli.archive")), temp.resolve("installation"));
        var outside = Files.createDirectory(temp.resolve("working directory"));
        writePercentProfile(temp);

        try (var server = new OrderServer(OrderServer.Mode.TIMEOUT_RECOVERY)) {
            var yaml = externalConfig(temp, server, 1);
            try (var run = start(installation, outside, "saturated-run", "run", yaml.toString())) {
                assertTrue(server.awaitCreate(Duration.ofSeconds(15)), () -> "No request received: " + run.output());
                var result = run.result();
                assertEquals(0, result.exit(), result.output());
                assertTrue(result.output().contains("OPEN planned=9 due=9 started=1 dropped=8"), result.output());
                assertTrue(result.output().contains("NO_VU_SLOT="), result.output());
                assertHttpAttempts(result, server);
            }
        }
    }

    private static void writePercentProfile(Path temp) throws IOException {
        var profiles = Files.createDirectory(temp.resolve("profiles"));
        Files.writeString(profiles.resolve("load.json"), """
                {"schemaVersion":1,"scenarios":[
                  {"name":"primary","path":"io.blaster.example.http.OrderScenario","tph":14400},
                  {"name":"secondary","path":"io.blaster.example.http.OrderScenario","tph":7200}],
                 "model":{"type":"open","startPercent":100,
                    "segments":[{"kind":"ramp","toPercent":200,"duration":"1s"}]}}
                """);
    }

    @Test
    void stopsOnlyTheSelectedProcess(@TempDir Path temp) throws Exception {
        var installation = unpack(Path.of(System.getProperty("blaster.cli.archive")), temp.resolve("installation"));
        var root = temp.resolve("local state");
        try (var server = new OrderServer(OrderServer.Mode.SUCCESS)) {
            var yaml = stoppableConfig(temp, server);
            try (var first = start(installation, temp, "stop-run-a", "run", yaml.toString(), "--state-dir",
                    root.toString())) {
                var firstId = first.awaitId();
                try (var second = start(installation, temp, "stop-run-b", "run", yaml.toString(), "--state-dir",
                        root.toString())) {
                    var secondId = second.awaitId();

                    assertNotEquals(firstId, secondId);
                    assertTrue(server.awaitCreate(Duration.ofSeconds(15)));

                    assertStop(installation, temp, root, firstId, 0, "stop-command-a");
                    assertStopped(first);
                    assertTrue(second.process().isAlive(), second::output);
                    assertFalse(Files.exists(root.resolve(secondId.toString()).resolve("stop.request")));

                    assertStop(installation, temp, root, firstId, 2, "stop-after-exit");
                    assertStop(installation, temp, root, secondId, 0, "stop-command-b");
                    assertStopped(second);

                    assertFalse(Files.exists(root.resolve(firstId.toString())));
                    assertFalse(Files.exists(root.resolve(secondId.toString())));
                }
            }
        }
    }

    @Test
    void rejectsAnAbandonedRegistration(@TempDir Path temp) throws Exception {
        var installation = unpack(Path.of(System.getProperty("blaster.cli.archive")), temp.resolve("installation"));
        var root = temp.resolve("local state");
        try (var server = new OrderServer(OrderServer.Mode.SUCCESS)) {
            var yaml = stoppableConfig(temp, server);
            try (var abandoned = start(installation, temp, "abandoned-run", "run", yaml.toString(), "--state-dir",
                    root.toString())) {
                var id = abandoned.awaitId();
                abandoned.kill();
                var entry = root.resolve(id.toString());
                assertTrue(Files.isRegularFile(entry.resolve("owner.lock")));
                assertStop(installation, temp, root, id, 2, "stop-after-crash");
                assertFalse(Files.exists(entry.resolve("stop.request")));
            }
        }
    }

    @Test
    @org.junit.jupiter.api.condition.DisabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void reportsOneGracefulOutcomeAfterTerminatingTheUnixLauncher(@TempDir Path temp) throws Exception {
        var installation = unpack(Path.of(System.getProperty("blaster.cli.archive")), temp.resolve("installation"));
        try (var server = new OrderServer(OrderServer.Mode.SUCCESS)) {
            var yaml = stoppableConfig(temp, server);
            var root = temp.resolve("state");
            try (var run = start(installation, temp, "signal-run", "run", yaml.toString(), "--state-dir",
                    root.toString())) {
                var id = run.awaitId();
                assertTrue(server.awaitCreate(Duration.ofSeconds(15)));
                run.process().destroy();
                var result = run.result();
                assertEquals(1, result.output().lines().filter(line -> line.startsWith("Run status=STOPPED ")).count(),
                        result.output());
                assertFalse(Files.exists(root.resolve(id.toString())));
            }
        }
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.MAC)
    void rejectsOtherUsersInExistingAndInheritedStateAcls(@TempDir Path temp) throws Exception {
        var installation = unpack(Path.of(System.getProperty("blaster.cli.archive")), temp.resolve("installation"));
        var yaml = Files.writeString(temp.resolve("run.yaml"), """
                schemaVersion: 1
                maxActiveUsers: 1
                scenarios:
                  - {name: orders, scenario: create-and-confirm, model: {type: open, usersPerSecond: 1, duration: 1ms}}
                clients:
                  orders: {protocol: http, baseUrl: 'http://127.0.0.1:8080/'}
                """);
        var mode = java.nio.file.attribute.PosixFilePermissions.fromString("rwx------");
        var attributes = java.nio.file.attribute.PosixFilePermissions.asFileAttribute(mode);
        var existing = Files.createDirectory(temp.resolve("existing state"), attributes);
        applyAcl(existing, "group:everyone allow list,search");
        assertEquals(mode, Files.getPosixFilePermissions(existing));
        assertStateAclRejected(installation, temp, yaml, existing, "existing-state-acl");

        var inherited = Files.createDirectory(temp.resolve("inheritable"), attributes);
        applyAcl(inherited, "group:everyone allow list,search,directory_inherit");
        var newState = inherited.resolve("new state");
        assertStateAclRejected(installation, temp, yaml, newState, "inherited-state-acl");
        assertEquals(mode, Files.getPosixFilePermissions(newState));
        try (var stop = start(installation, temp, "stop-unsafe-state-acl", "stop",
                UUID.randomUUID().toString(), "--state-dir", existing.toString())) {
            var result = stop.result();
            assertEquals(3, result.exit(), result.output());
            assertTrue(result.output().contains("ACL"), result.output());
        }

        var ownerOnly = Files.createDirectory(temp.resolve("owner state"), attributes);
        applyAcl(ownerOnly, "user:" + System.getProperty("user.name") + " allow list,search");
        try (var run = start(installation, temp, "owner-state-acl", "run", yaml.toString(), "--state-dir",
                ownerOnly.toString())) {
            var result = run.result();
            assertEquals(0, result.exit(), result.output());
            assertTrue(RUN_ID.matcher(result.output()).find(), result.output());
        }
    }

    private static void applyAcl(Path directory, String entry) throws Exception {
        var result = launchProcess(List.of("/bin/chmod", "+a", entry, directory.toString()), directory.getParent());
        assertEquals(0, result.exit(), result.output());
    }

    private static void assertStateAclRejected(Path installation, Path cwd, Path yaml, Path state, String log)
            throws Exception {
        try (var run = start(installation, cwd, log, "run", yaml.toString(), "--state-dir", state.toString())) {
            var result = run.result();
            assertEquals(3, result.exit(), result.output());
            assertTrue(result.output().contains("ACL"), result.output());
            assertFalse(RUN_ID.matcher(result.output()).find(), result.output());
            try (var entries = Files.list(state)) {
                assertTrue(entries.findAny().isEmpty());
            }
        }
    }

    private static Path stoppableConfig(Path directory, OrderServer server) throws IOException {
        return Files.writeString(directory.resolve("long.yaml"), """
                schemaVersion: 1
                maxActiveUsers: 1
                scenarios:
                  - {name: orders, scenario: create-and-confirm, model: {type: open, usersPerSecond: 2, duration: 2m}}
                clients:
                  orders: {protocol: http, baseUrl: '%s'}
                """.formatted(server.baseUrl()));
    }

    private static Path externalConfig(Path directory, OrderServer server, int cap) throws IOException {
        return Files.writeString(directory.resolve("external.yaml"), """
                schemaVersion: 1
                maxActiveUsers: %d
                profile: profiles/load.json
                clients:
                  orders: {protocol: http, baseUrl: '%s'}
                """.formatted(cap, server.baseUrl()));
    }

    private static void assertHttpAttempts(Result result, OrderServer server) {
        int attempts = server.requests().size();
        assertTrue(attempts > 0);
        assertTrue(result.output().lines().anyMatch(line -> line.startsWith("TOTAL ")
                && line.contains(" attempts=" + attempts + " ")), result.output());
    }

    private static void assertStop(Path installation, Path cwd, Path root, UUID id, int expected, String log)
            throws Exception {
        try (var command = start(installation, cwd, log, "stop", id.toString(), "--state-dir", root.toString())) {
            var result = command.result();
            assertEquals(expected, result.exit(), result.output());
            assertTrue(result.output().contains((expected == 0 ? "Stop requested: " : "No active run: ") + id),
                    result.output());
        }
    }

    private static void assertStopped(Child run) throws InterruptedException {
        var result = run.result();
        assertEquals(5, result.exit(), result.output());
        assertEquals(1, result.output().lines().filter(line -> line.startsWith("Run status=STOPPED ")).count(),
                result.output());
    }

    private static Path acceptanceLog(String name) throws IOException {
        return Files.createDirectories(Path.of(System.getProperty("blaster.cli.reports"))).resolve(name + ".log");
    }

    private static void retain(String name, Result result) throws IOException {
        Files.writeString(acceptanceLog(name), result.output());
    }

    private static Child start(Path installation, Path cwd, String log, String... args) throws IOException {
        var command = launcher(installation);
        command.addAll(List.of(args));
        var output = acceptanceLog(log);
        return new Child(process(command, cwd, output), output);
    }

    private static void assertInvalidYaml(Path installation, Path outside, Path yaml, String document,
            String feature) throws Exception {
        Files.writeString(yaml, document);
        var invalid = launch(installation, outside, "validate", yaml);
        assertEquals(2, invalid.exit(), invalid.output());
        assertTrue(invalid.output().contains("YAML " + feature + " are unsupported"), invalid.output());
    }

    private static void assertOpenRun(Path installation, Path outside, Path yaml, OrderServer server)
            throws Exception {
        int beforeOpen = server.requests().size();
        var open = launch(installation, outside, "run", yaml);
        assertEquals(0, open.exit(), open.output());
        assertTrue(open.output().contains("Run status=COMPLETED"), open.output());
        assertTrue(open.output().contains("OPEN planned=3 due=3"), open.output());
        assertTrue(open.output().contains("scheduled_to_iteration_end samples="), open.output());

        int actualRequests = server.requests().size() - beforeOpen;
        assertTrue(actualRequests > 0, open.output());
        assertTrue(open.output().lines().anyMatch(line -> line.startsWith("TOTAL ")
                && line.contains("attempts=" + actualRequests + " successes=" + actualRequests + " ")),
                open.output());
    }

    private static void assertUnsupportedYaml(Path installation, Path outside, Path yaml, String validYaml)
            throws Exception {
        var anchor = validYaml.replace("maxActiveUsers: 1", "maxActiveUsers: &cap 1");
        var scalarAlias = anchor.replace("vus: 1", "vus: *cap");
        var collectionAlias = validYaml.replace("model: {", "model: &closed {")
                .replace("  orders: {protocol:", "  extra: *closed\n  orders: {protocol:");
        assertInvalidYaml(installation, outside, yaml, anchor, "anchors");
        assertInvalidYaml(installation, outside, yaml, scalarAlias, "aliases");
        assertInvalidYaml(installation, outside, yaml, collectionAlias, "aliases");
    }

    private static void verifyDistribution(Path installation) throws IOException {
        try (var jar = new JarFile(installation.resolve("lib/blaster-http-netty.jar").toFile())) {
            assertNotNull(jar.getJarEntry("META-INF/services/io.blaster.spi.ProtocolProvider"));
        }

        assertTrue(Files.isRegularFile(installation.resolve("bin/blaster")));
        assertTrue(Files.isRegularFile(installation.resolve("bin/blaster.bat")));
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

    private static ArrayList<String> launcher(Path home) {
        var command = new ArrayList<>(WINDOWS ? List.of("cmd.exe", "/d", "/c", "call") : List.of("sh"));
        command.add(home.resolve(WINDOWS ? "bin/blaster.bat" : "bin/blaster").toString());
        return command;
    }

    private static Result launch(Path home, Path cwd, String mode, Path config) throws Exception {
        var command = launcher(home);
        command.addAll(List.of(mode, config.toString()));
        return launchProcess(command, cwd);
    }

    private static Result launchProcess(List<String> command, Path cwd) throws Exception {
        var log = Files.createTempFile(cwd, "blaster", ".log");
        try (var child = new Child(process(command, cwd, log), log)) {
            return child.result();
        }
    }

    private static Process process(List<String> command, Path cwd, Path log) throws IOException {
        var builder = new ProcessBuilder(command).directory(cwd.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        builder.environment().put("JAVA_HOME", System.getProperty("java.home"));
        return builder.start();
    }

    private record Child(Process process, Path log) implements AutoCloseable {
        UUID awaitId() throws InterruptedException {
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            do {
                var match = RUN_ID.matcher(output());
                if (match.find()) {
                    return UUID.fromString(match.group(1));
                }
                Thread.sleep(Duration.ofMillis(25));
            } while (process.isAlive() && System.nanoTime() - deadline < 0);
            return fail("Run did not publish an ID: " + output());
        }

        String output() {
            try {
                return Files.readString(log);
            } catch (IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }

        Result result() throws InterruptedException {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), () -> "Command did not exit: " + output());
            return new Result(process.exitValue(), output());
        }

        void kill() throws InterruptedException {
            var children = process.descendants().toList();
            children.forEach(ProcessHandle::destroyForcibly);
            if (process.isAlive()) {
                process.destroyForcibly();
            }
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
            for (var child : children) {
                try {
                    child.onExit().get(5, TimeUnit.SECONDS);
                } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
                    fail("Child process did not exit", failure);
                }
            }
        }

        @Override
        public void close() throws InterruptedException {
            if (process.isAlive()) {
                kill();
            }
        }
    }

    private record Result(int exit, String output) {
    }
}
