package io.blaster.example.http;

import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class OrderProfileTest {
    @Test
    void recordsOnlyTheMeasuredRunAndKeepsItsCountersSeparate(@TempDir Path temp) throws Exception {
        var window = Duration.ofMillis(500);
        var result = OrderProfile.capture(temp, window, window);
        var warmup = result.warmup();
        var measured = result.measured();
        assertNotEquals(warmup.runId(), measured.runId());
        assertTrue(warmup.httpMetrics().total().completed() > 0);
        assertTrue(measured.httpMetrics().total().completed() > 0);
        assertEquals(2 * measured.iterationCounts().succeeded(), measured.httpMetrics().total().successes());
        assertEquals(measured.iterationCounts().succeeded(), measured.httpMetrics().actions().get("createOrder").completed());
        assertTrue(measured.httpMetrics().windowDuration().orElseThrow().compareTo(window) >= 0);
        assertEquals(temp.resolve(measured.runId().toString()), result.directory());

        var prefix = "blaster-vu/" + measured.runId() + "/";
        var warmupPrefix = "blaster-vu/" + warmup.runId() + "/";
        var expected = LongStream.rangeClosed(1, OrderProfile.USERS).mapToObj(id -> prefix + id)
                .collect(Collectors.toSet());
        Set<String> started = new HashSet<>();
        Set<String> ended = new HashSet<>();
        try (var recording = new RecordingFile(result.directory().resolve("profile.jfr"))) {
            while (recording.hasMoreEvents()) {
                var event = recording.readEvent();
                var type = event.getEventType().getName();
                if (type.equals("jdk.VirtualThreadStart") || type.equals("jdk.VirtualThreadEnd")) {
                    var thread = event.getThread().getJavaName();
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
