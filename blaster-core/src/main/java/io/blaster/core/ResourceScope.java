package io.blaster.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.function.Consumer;

import static io.blaster.api.Failure.Phase.RESOURCE_CLOSE;

/**
 * Owns resources registered during one lifecycle. Registration is serialized with
 * handoff and close. A scope passed to a runner accepts registrations until handoff.
 */
public final class ResourceScope {
    private enum State {
        OPEN, TRANSFERRED, CLOSED
    }

    private Deque<AutoCloseable> resources = new ArrayDeque<>();
    private State state = State.OPEN;

    public synchronized <T extends AutoCloseable> T register(T resource) {
        if (state != State.OPEN) {
            throw new IllegalStateException("Resource scope no longer accepts registrations");
        }
        resources.push(Objects.requireNonNull(resource, "resource"));
        return resource;
    }

    synchronized void transferToRun() {
        if (state != State.OPEN) {
            throw new IllegalStateException("Resource scope has already been transferred or closed");
        }
        state = State.TRANSFERRED;
    }

    void close(CleanupFailures failures, Consumer<Error> onFatal) {
        Deque<AutoCloseable> closing;
        synchronized (this) {
            if (state == State.CLOSED) {
                return;
            }
            state = State.CLOSED;
            closing = resources;
            resources = null;
        }
        while (!closing.isEmpty()) {
            try {
                closing.pop().close();
            } catch (Throwable failure) {
                failures.add(RESOURCE_CLOSE, failure);
                if (failure instanceof Error error && !(error instanceof AssertionError)) {
                    onFatal.accept(error);
                }
            } finally {
                failures.captureInterrupt();
            }
        }
    }
}
