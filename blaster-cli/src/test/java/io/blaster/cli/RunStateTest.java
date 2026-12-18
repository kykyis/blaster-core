package io.blaster.cli;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class RunStateTest {
    @TempDir
    Path temp;

    @Test
    void rejectsUnavailableWindowsAclBeforeReadingTheOwner() throws IOException {
        var archive = temp.resolve("state.zip");
        try (var zip = FileSystems.newFileSystem(archive, Map.of("create", "true"))) {
            var directory = Files.createDirectory(zip.getPath("/state"));

            var failure = assertThrows(IOException.class, () -> StateDirectory.windowsAcl(directory));
            assertEquals("Cannot verify state directory ACL", failure.getMessage());
        }
    }

    @Test
    void holdsTheOwnerLockAndWatchesOnlyTheMatchingMarker() throws Exception {
        var root = temp.resolve("private");
        var firstId = UUID.randomUUID();
        var secondId = UUID.randomUUID();
        var first = root.resolve(firstId.toString());
        var second = root.resolve(secondId.toString());
        var firstStop = new CountDownLatch(1);
        var secondStop = new CountDownLatch(1);
        try (var firstRun = new RunState(root); var secondRun = new RunState(root)) {
            firstRun.register(firstId, firstStop::countDown);
            secondRun.register(secondId, secondStop::countDown);
            assertTrue(RunState.requestStop(root, firstId));
            assertTrue(RunState.requestStop(root, firstId));
            assertTrue(firstStop.await(5, TimeUnit.SECONDS));
            assertEquals(1, secondStop.getCount());
            assertTrue(RunState.requestStop(root, secondId));
            assertTrue(secondStop.await(5, TimeUnit.SECONDS));
        }
        assertFalse(Files.exists(first));
        assertFalse(Files.exists(second));
        assertFalse(RunState.requestStop(root, firstId));
        assertFalse(RunState.requestStop(root, secondId));
    }

    @Test
    void leavesAnUnlockedEntryUntouchedEvenIfItContainsAnOldMarker() throws Exception {
        var root = temp.resolve("private");
        try (var state = new RunState(root)) {
            var id = UUID.randomUUID();
            var entry = Files.createDirectory(root.resolve(id.toString()));
            Files.createFile(entry.resolve(RunState.OWNER_LOCK));
            assertFalse(RunState.requestStop(root, id));
            assertFalse(Files.exists(entry.resolve(RunState.STOP_REQUEST)));
            Files.createFile(entry.resolve(RunState.STOP_REQUEST));
            assertFalse(RunState.requestStop(root, id));
            assertTrue(Files.exists(entry.resolve(RunState.STOP_REQUEST)));
        }
    }

    @Test
    void absentStateDirectoryIsNotAnIoFailure() throws Exception {
        var root = temp.resolve("private");
        assertFalse(RunState.requestStop(root, UUID.randomUUID()));
        assertFalse(Files.exists(root));
        var file = Files.createFile(root);
        assertThrows(IOException.class, () -> RunState.requestStop(file, UUID.randomUUID()));
    }

    private void verifySymbolicLinkRejection() throws IOException {
        var target = temp.resolve("private");
        try (var state = new RunState(target)) {
            var link = Files.createSymbolicLink(temp.resolve("link"), target);

            assertThrows(IOException.class, () -> new RunState(link));
            assertThrows(IOException.class, () -> RunState.requestStop(link, UUID.randomUUID()));
        }
    }

    @Test
    void rejectsPathsThatCannotHoldPrivateState() throws IOException {
        var file = Files.createFile(temp.resolve("file"));
        assertThrows(IOException.class, () -> new RunState(file));
        if (Files.getFileAttributeView(temp, PosixFileAttributeView.class) != null) {
            verifySymbolicLinkRejection();
            var open = Files.createDirectory(temp.resolve("open"),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwxr-xr-x")));
            assertThrows(IOException.class, () -> new RunState(open));
        }
    }
}
