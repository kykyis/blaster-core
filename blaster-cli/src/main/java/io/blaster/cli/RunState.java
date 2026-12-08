package io.blaster.cli;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

/** Owns one registration until the CLI finishes reporting the run. */
final class RunState implements AutoCloseable {
    static final String OWNER_LOCK = "owner.lock";
    static final String STOP_REQUEST = "stop.request";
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
        var directory = Files.createDirectory(root.resolve(id.toString()));
        entry = directory;
        channel = FileChannel.open(entry.resolve(OWNER_LOCK), CREATE_NEW, READ, WRITE, NOFOLLOW_LINKS);
        owner = channel.lock(0, 1, false);
        var marker = entry.resolve(STOP_REQUEST);
        watcher = Thread.startVirtualThread(() -> watch(marker, requestStop));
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
        try (FileChannel ignored = channel; FileLock lock = owner) {
            if (entry != null) {
                Files.deleteIfExists(entry.resolve(STOP_REQUEST));
            }
        }
        if (entry != null) {
            Files.deleteIfExists(entry.resolve(OWNER_LOCK));
            Files.deleteIfExists(entry);
        }
        if (watchFailure != null) {
            throw watchFailure;
        }
    }
}
