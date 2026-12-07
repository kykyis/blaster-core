package io.blaster.core.lifecycle;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.function.Consumer;

import io.blaster.core.internal.lifecycle.CleanupFailures;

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

    public synchronized Ownership transferToRun() {
        if (state != State.OPEN) {
            throw new IllegalStateException("Resource scope has already been transferred or closed");
        }
        state = State.TRANSFERRED;
        return new Ownership();
    }

    @Override
    public void close() throws Exception {
        var failures = new CleanupFailures();
        var closing = detach(false);
        failures.captureInterrupt();
        try {
            drain(closing, resource -> failures.closeResource(resource, error -> {}));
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

    /** Visits the registered resources in close order and stops further registration. */
    public void drain(Consumer<AutoCloseable> closeResource) {
        drain(detach(false), closeResource);
    }

    /** The run's exclusive right to drain a transferred scope. */
    public final class Ownership {
        private Ownership() {}

        public void drain(Consumer<AutoCloseable> closeResource) {
            drainTransferred(closeResource);
        }
    }

    private void drainTransferred(Consumer<AutoCloseable> closeResource) {
        drain(detach(true), closeResource);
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

    private static void drain(Deque<AutoCloseable> closing, Consumer<AutoCloseable> closeResource) {
        while (!closing.isEmpty()) {
            closeResource.accept(closing.pop());
        }
    }
}
