package io.blaster.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class RunYamlTest {
    static final String VALID = """
            schemaVersion: 1
            maxActiveUsers: 4
            scenarios:
              - name: orders
                scenario: create-and-confirm
                model: {type: closed, vus: 2, duration: 30s}
            """;

    @TempDir Path temp;

    @Test
    void readsInlineClosedSettingsWithFieldLocations() throws Exception {
        var config = RunYaml.read(write(VALID));
        assertEquals("orders", config.name());
        assertEquals("create-and-confirm", config.scenario());
        assertEquals(2, config.users());
        assertEquals(4, config.maxActiveUsers());
        assertEquals(Duration.ofSeconds(30), config.duration());
        assertEquals(6, config.positions().get("/scenarios/0/model/vus").line());
    }

    @Test
    void attachesSourcesToSyntaxAndReadErrors() throws Exception {
        var invalid = write("scenarios: [");
        assertEquals(invalid, assertThrows(ConfigException.class, () -> RunYaml.read(invalid)).source());
        var missing = temp.resolve("missing.yaml");
        var failure = assertThrows(ConfigException.class, () -> RunYaml.read(missing));
        assertEquals(missing, failure.source());
        assertEquals("", failure.pointer());
    }

    Path write(String yaml) throws Exception {
        return Files.writeString(temp.resolve("run.yaml"), yaml);
    }
}
