package io.blaster.example.http;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class OrderDemoTest {
    @TempDir
    Path temp;

    @Test
    void rejectsUnknownOrMissingModesInTheLauncher() throws Exception {
        for (var args : List.of(List.of("unknown"), List.<String>of(), List.of("success", "extra"))) {
            var result = launch(classpath(), args);
            assertEquals(2, result.code(), result.output());
            assertEquals("Usage: OrderDemo <success|missing-field|timeout-recovery>", result.output().strip());
        }
    }

    @Test
    void returnsFailureWhenTheProviderIsUnavailable() throws Exception {
        String withoutProvider = Arrays.stream(classpath().split(Pattern.quote(File.pathSeparator)))
                .filter(entry -> !entry.endsWith("blaster-http-netty.jar")).collect(Collectors.joining(File.pathSeparator));
        var result = launch(withoutProvider, List.of("success"));
        assertEquals(1, result.code(), result.output());
        assertTrue(result.output().contains("Unknown ProtocolProvider ID"), result.output());
    }

    private static String classpath() {
        return System.getProperty("order.demo.classpath");
    }

    private Result launch(String classpath, List<String> args) throws Exception {
        var java = ProcessHandle.current().info().command().orElseThrow();
        var command = new ArrayList<>(List.of(java, "-cp", classpath, OrderDemo.class.getName()));
        command.addAll(args);

        var log = Files.createTempFile(temp, "order-demo-", ".log");
        var process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(25, TimeUnit.SECONDS), "Order demo did not exit");
            return new Result(process.exitValue(), Files.readString(log));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private record Result(int code, String output) {}
}
