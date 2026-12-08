package io.blaster.cli;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;

class RunStateTest {
    @TempDir Path temp;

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
            try (var probe = FileChannel.open(first.resolve(RunState.OWNER_LOCK), WRITE)) {
                assertThrows(OverlappingFileLockException.class, () -> probe.tryLock(0, 1, false));
            }
            Files.createFile(first.resolve(RunState.STOP_REQUEST));
            assertTrue(firstStop.await(5, TimeUnit.SECONDS));
            assertEquals(1, secondStop.getCount());
            Files.createFile(second.resolve(RunState.STOP_REQUEST));
            assertTrue(secondStop.await(5, TimeUnit.SECONDS));
        }
        assertFalse(Files.exists(first));
        assertFalse(Files.exists(second));
    }

    @Test
    void rejectsPathsThatCannotHoldPrivateState() throws IOException {
        var file = Files.createFile(temp.resolve("file"));
        assertThrows(IOException.class, () -> new RunState(file));
        if (Files.getFileAttributeView(temp, PosixFileAttributeView.class) != null) {
            var open = Files.createDirectory(temp.resolve("open"),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwxr-xr-x")));
            assertThrows(IOException.class, () -> new RunState(open));
        }
    }
}
