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
public final class ResourceScope implements AutoCloseable {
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

    public synchronized void transferToRun() {
        if (state != State.OPEN) {
            throw new IllegalStateException("Resource scope has already been transferred or closed");
        }
        state = State.TRANSFERRED;
    }

    @Override
    public void close() throws Exception {
        var failures = new CleanupFailures();
        var closing = detach(false);
        failures.captureInterrupt();
        try {
            close(closing, failures, error -> {});
        } finally {
            if (failures.interrupted()) {
                Thread.currentThread().interrupt();
            }
        }
        var issues = failures.all();
        if (!issues.isEmpty()) {
            Throwable first = issues.getFirst().cause();
            for (var item : issues.subList(1, issues.size())) {
                if (item.cause() != first) {
                    first.addSuppressed(item.cause());
                }
            }
            if (first instanceof Error error) {
                throw error;
            }
            throw (Exception) first;
        }
    }

    public void close(CleanupFailures failures, Consumer<Error> onFatal) {
        close(detach(true), failures, onFatal);
    }

    private synchronized Deque<AutoCloseable> detach(boolean owner) {
        if (state == State.CLOSED) {
            return new ArrayDeque<>();
        }
        if (state == State.TRANSFERRED && !owner) {
            throw new IllegalStateException("The run owns this resource scope");
        }
        state = State.CLOSED;
        var closing = resources;
        resources = null;
        return closing;
    }

    private void close(Deque<AutoCloseable> closing, CleanupFailures failures, Consumer<Error> onFatal) {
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
