package io.blaster.example.http;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import io.blaster.core.run.result.ConsoleReport;

import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class OrderProfileTest {
    @Test
    void rejectsFailedOrdersBeforePublishingAProfile(@TempDir Path temp) throws Exception {
        var window = Duration.ofMillis(500);
        var provenance = new OrderProfile.Provenance("test-commit", "test-netty");
        var failure = assertThrows(IllegalStateException.class, () -> OrderProfile.capture(temp, window, window,
                provenance, OrderServer.Mode.MISSING_FIELD));
        assertTrue(failure.getMessage().contains("Warmup failed the order scenario acceptance check"));
        assertTrue(failure.getMessage().contains("CANNOT_EXTRACT_DATA"));
        try (var artifacts = Files.list(temp)) {
            assertEquals(0, artifacts.count());
        }
    }

    @Test
    void recordsOnlyTheMeasuredRunAndKeepsItsCountersSeparate(@TempDir Path temp) throws Exception {
        var window = Duration.ofMillis(500);
        var provenance = new OrderProfile.Provenance("0123456789abcdef0123456789abcdef01234567", "test-netty");
        var result = OrderProfile.capture(temp, window, window, provenance);
        var warmup = result.warmup();
        var measured = result.measured();

        assertNotEquals(warmup.runId(), measured.runId());
        assertTrue(warmup.httpMetrics().total().completed() > 0);
        assertTrue(measured.httpMetrics().total().completed() > 0);
        assertEquals(measured.actionCounts().total(), measured.httpMetrics().total().completed());
        assertEquals(measured.iterationCounts().total(),
                measured.httpMetrics().actions().get("createOrder").completed());
        assertTrue(measured.httpMetrics().windowDuration().orElseThrow().compareTo(window) >= 0);
        assertEquals(temp.resolve(measured.runId().toString()), result.directory());

        var prefix = "blaster-vu/" + measured.runId() + "/";
        var warmupPrefix = "blaster-vu/" + warmup.runId() + "/";
        var expected = LongStream.rangeClosed(1, OrderProfile.USERS).mapToObj(id -> prefix + id)
                .collect(Collectors.toSet());
        assertRecording(result.directory(), prefix, warmupPrefix, expected);

        assertEquals(ConsoleReport.format(measured), Files.readString(result.directory().resolve("console.txt")));
        assertRunProperties(result, provenance, window);
    }

    private static void assertRunProperties(OrderProfile.Capture result, OrderProfile.Provenance provenance,
            Duration window) throws Exception {
        var parameters = new Properties();
        try (var reader = Files.newBufferedReader(result.directory().resolve("run.properties"))) {
            parameters.load(reader);
        }

        assertEquals(result.measured().runId().toString(), parameters.getProperty("run.id"));
        assertEquals(result.warmup().runId().toString(), parameters.getProperty("warmup.run.id"));
        assertEquals(provenance.commit(), parameters.getProperty("git.commit"));
        assertEquals(provenance.nettyVersion(), parameters.getProperty("netty.version"));

        assertEquals("profile", parameters.getProperty("jfr.configuration"));
        assertEquals("true", parameters.getProperty("jfr.setting.jdk.VirtualThreadStart#enabled"));
        assertEquals(window.toString(), parameters.getProperty("run.admissionWindow"));
        assertEquals("PT1S", parameters.getProperty("http.requestTimeout"));
        assertEquals("4", parameters.getProperty("http.maxConnectionsPerOrigin"));

        assertNotNull(parameters.getProperty("jvm.arguments.count"));
        assertNotNull(parameters.getProperty("os.arch"));
    }

    private static void assertRecording(Path directory, String prefix, String warmupPrefix, Set<String> expected)
            throws Exception {
        Set<String> started = new HashSet<>();
        Set<String> ended = new HashSet<>();
        try (var recording = new RecordingFile(directory.resolve("profile.jfr"))) {
            while (recording.hasMoreEvents()) {
                var event = recording.readEvent();
                var type = event.getEventType().getName();
                if (type.equals("jdk.VirtualThreadStart") || type.equals("jdk.VirtualThreadEnd")) {
                    var thread = event.getThread().getJavaName();
                    if (thread == null) {
                        continue;
                    }
                    assertFalse(thread.startsWith(warmupPrefix));
                    if (thread.startsWith(prefix)) {
                        assertTrue((type.equals("jdk.VirtualThreadStart") ? started : ended).add(thread));
                    }
                }
            }
        }

        assertEquals(expected, started);
        assertEquals(expected, ended);
    }
}
