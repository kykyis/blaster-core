package io.blaster.cli;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class StarterProjectTest {
    @TempDir
    Path temp;

    @Test
    void keepsAnExistingProjectAndRollsBackOnlyTheNewProjectOnFailure() throws IOException {
        var existing = Files.createDirectory(temp.resolve("existing"));
        var sentinel = Files.writeString(existing.resolve("run.yaml"), "original");
        assertThrows(FileAlreadyExistsException.class, () -> StarterProject.create(existing, List.of()));
        var project = temp.resolve("starter");
        var library = Files.writeString(temp.resolve("sample.jar"), "first");
        assertThrows(IOException.class,
                () -> StarterProject.create(project, List.of(library, temp.resolve("missing.jar"))));
        assertFalse(Files.exists(project));
        assertEquals("original", Files.readString(sentinel));
        assertEquals("first", Files.readString(library));
    }
}
