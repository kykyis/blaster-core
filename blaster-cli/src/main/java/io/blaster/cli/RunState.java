package io.blaster.cli;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

/** Owns one registration until the CLI finishes reporting the run. */
final class RunState implements AutoCloseable {
    static final String OWNER_LOCK = "owner.lock";
    static final String STOP_REQUEST = "stop.request";
    private static final Object ACCESS = new Object();
    // Closing a second channel to a locked file can release process-owned locks on POSIX.
    private static final Map<Path, RunState> LOCAL = new HashMap<>();
    private static final Duration POLL = Duration.ofMillis(25);

    private final Path root;
    private Path entry;
    private FileChannel channel;
    private FileLock owner;
    private Thread watcher;
    private volatile IOException watchFailure;

    RunState(Path root) throws IOException {
        this.root = StateDirectory.open(root, true);
    }

    void register(UUID id, Runnable requestStop) throws IOException {
        synchronized (ACCESS) {
            entry = Files.createDirectory(root.resolve(id.toString()));
            channel = FileChannel.open(entry.resolve(OWNER_LOCK), CREATE_NEW, READ, WRITE, NOFOLLOW_LINKS);
            owner = channel.lock(0, 1, false);
            LOCAL.put(entry, this);
            var marker = entry.resolve(STOP_REQUEST);
            watcher = Thread.startVirtualThread(() -> watch(marker, requestStop));
        }
    }

    /** Serializes marker creation with owner withdrawal using a second byte of the lock file. */
    static boolean requestStop(Path root, UUID id) throws IOException {
        try {
            var directory = StateDirectory.open(root, false).resolve(id.toString());
            synchronized (ACCESS) {
                if (!Files.readAttributes(directory, BasicFileAttributes.class, NOFOLLOW_LINKS).isDirectory()) {
                    return false;
                }
                var local = LOCAL.get(directory);
                if (local != null) {
                    try (var request = local.channel.lock(1, 1, false)) {
                        writeMarker(directory);
                        return true;
                    }
                }
                var lockFile = directory.resolve(OWNER_LOCK);
                if (!Files.readAttributes(lockFile, BasicFileAttributes.class, NOFOLLOW_LINKS).isRegularFile()) {
                    throw new IOException("Owner lock must be a regular file: " + lockFile);
                }
                try (var remote = FileChannel.open(lockFile, READ, WRITE, NOFOLLOW_LINKS);
                        var request = remote.lock(1, 1, false);
                        var probe = remote.tryLock(0, 1, false)) {
                    if (probe != null) {
                        return false;
                    }
                    writeMarker(directory);
                    return true;
                }
            }
        } catch (NoSuchFileException absent) {
            return false;
        }
    }

    private static void writeMarker(Path directory) throws IOException {
        var marker = directory.resolve(STOP_REQUEST);
        try {
            Files.createFile(marker);
        } catch (FileAlreadyExistsException existing) {
            if (!hasMarker(marker)) {
                throw new IOException("Stop request disappeared: " + marker, existing);
            }
        }
    }

    private void watch(Path marker, Runnable requestStop) {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                if (hasMarker(marker)) {
                    requestStop.run();
                    return;
                }
                Thread.sleep(POLL);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException failure) {
            watchFailure = failure;
            requestStop.run();
        }
    }

    static boolean hasMarker(Path marker) throws IOException {
        BasicFileAttributes attrs;
        try {
            attrs = Files.readAttributes(marker, BasicFileAttributes.class, NOFOLLOW_LINKS);
        } catch (NoSuchFileException absent) {
            return false;
        }
        if (!attrs.isRegularFile() || attrs.size() != 0) {
            throw new IOException("Invalid stop request marker: " + marker);
        }
        return true;
    }

    @Override
    public void close() throws IOException {
        if (watcher != null) {
            watcher.interrupt();
            try {
                watcher.join();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        synchronized (ACCESS) {
            try {
                withdraw();
            } catch (IOException failure) {
                if (watchFailure != null && watchFailure != failure) {
                    failure.addSuppressed(watchFailure);
                }
                throw failure;
            }
        }
        if (watchFailure != null) {
            throw watchFailure;
        }
    }

    private void withdraw() throws IOException {
        if (entry == null) {
            return;
        }
        var directory = entry;
        try (FileChannel held = channel) {
            if (owner != null) {
                try (var request = held.lock(1, 1, false); var lock = owner) {
                    Files.deleteIfExists(directory.resolve(STOP_REQUEST));
                }
            }
        } finally {
            LOCAL.remove(directory);
        }
        if (channel != null) {
            Files.deleteIfExists(directory.resolve(OWNER_LOCK));
        }
        Files.delete(directory);
        entry = null;
    }
}
