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

    @Test
    void rejectsAnUnusedAnchorAtItsSourcePosition() throws Exception {
        rejectYamlFeature(VALID.replace("maxActiveUsers: 4", "maxActiveUsers: &cap 4"), "&cap", "anchors");
    }

    @Test
    void rejectsAScalarAliasAtTheUseSite() throws Exception {
        var yaml = VALID.replace("maxActiveUsers: 4", "maxActiveUsers: &cap 4").replace("vus: 2", "vus: *cap");
        rejectYamlFeature(yaml, "*cap", "aliases");
    }

    @Test
    void rejectsACollectionAliasAtTheUseSite() throws Exception {
        var yaml = VALID.replace("model: {", "model: &closed {") + "clients: *closed\n";
        rejectYamlFeature(yaml, "*closed", "aliases");
    }

    @Test
    void acceptsAnchorAndAliasCharactersInCommentsAndQuotedValues() throws Exception {
        var yaml = VALID.replace("name: orders", "name: 'orders & *' # &anchor *alias");
        assertEquals("orders & *", RunYaml.read(write(yaml)).name());
    }

    private void rejectYamlFeature(String yaml, String token, String feature) throws Exception {
        var file = write(yaml);
        var failure = assertThrows(ConfigException.class, () -> RunYaml.read(file));
        assertEquals(ConfigException.Kind.STRUCTURE, failure.kind());
        assertEquals(file, failure.source());
        assertTrue(failure.getMessage().contains("YAML " + feature + " are unsupported"));
        int offset = yaml.indexOf(token);
        assertEquals(yaml.substring(0, offset).chars().filter(c -> c == '\n').count() + 1, failure.line());
        assertEquals(offset - yaml.lastIndexOf('\n', offset), failure.column());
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
