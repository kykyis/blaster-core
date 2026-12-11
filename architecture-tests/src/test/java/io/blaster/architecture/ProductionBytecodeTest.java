package io.blaster.architecture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductionBytecodeTest {
    @TempDir
    Path root;

    @Test
    void rejectsEmptyExpectedRoot() {
        var failure = assertThrows(IllegalStateException.class,
                () -> ProductionBytecode.importRoots(Map.of(":fixture", List.of(root))));
        assertTrue(failure.getMessage().contains(":fixture has no class files"));
    }

    @Test
    void rejectsMissingExpectedRoot() {
        var failure = assertThrows(IllegalStateException.class,
                () -> ProductionBytecode.importRoots(Map.of(":fixture", List.of(root.resolve("missing")))));
        assertTrue(failure.getMessage().contains(":fixture is missing production class root"));
    }

    @Test
    void rejectsDuplicateRoot() throws IOException {
        var name = ProductionBytecodeTest.class.getName().replace('.', '/') + ".class";
        var file = root.resolve(name);
        Files.createDirectories(file.getParent());
        try (var input = ProductionBytecodeTest.class.getResourceAsStream("/" + name)) {
            Files.copy(input, file);
        }

        var failure = assertThrows(IllegalStateException.class,
                () -> ProductionBytecode.importRoots(Map.of(":fixture", List.of(root, root))));
        assertTrue(failure.getMessage().contains("Duplicate production class root for :fixture"));
    }
}
