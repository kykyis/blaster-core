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

    @Test
    void rejectsUnsupportedStructureWithPointers() throws Exception {
        reject(VALID.replace("schemaVersion: 1", "schemaVersion: 2"), "/schemaVersion");
        reject(VALID.replace("schemaVersion: 1", "schemaVersion: 1\nschemaVersion: 1"), "/schemaVersion");
        reject(VALID.replace("vus: 2", "vus: -2"), "/scenarios/0/model/vus");
        reject(VALID.replace("duration: 30s", "duration: 30s, 'extra/~': 1"), "/scenarios/0/model/extra~1~0");
        reject(VALID + "---\n" + VALID, "");
        reject("deep: " + "[".repeat(65) + "0" + "]".repeat(65), "");
        reject("#" + "x".repeat(1_048_576), "");
        var semantic = assertThrows(ConfigException.class, () -> RunYaml.read(write(VALID.replace("vus: 2", "vus: 5"))));
        assertEquals(ConfigException.Kind.SEMANTIC, semantic.kind());
        assertEquals("/scenarios/0/model/vus", semantic.pointer());
    }

    private void reject(String yaml, String path) throws Exception {
        var file = write(yaml);
        var failure = assertThrows(ConfigException.class, () -> RunYaml.read(file));
        assertEquals(ConfigException.Kind.STRUCTURE, failure.kind());
        assertEquals(path, failure.pointer());
    }

    Path write(String yaml) throws Exception {
        return Files.writeString(temp.resolve("run.yaml"), yaml);
    }
}
