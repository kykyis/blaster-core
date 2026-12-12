package io.blaster.core.lifecycle;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.function.Consumer;

import io.blaster.api.data.NamedDataPools;
import io.blaster.api.state.ScopedState;
import io.blaster.core.internal.lifecycle.CleanupFailures;
import io.blaster.core.internal.lifecycle.ResourceScopeAccess;

/**
 * Owns resources registered during one lifecycle. Registration is serialized with
 * handoff and close. A scope passed to a runner accepts registrations until handoff.
 */
public final class ResourceScope implements AutoCloseable {
    static {
        ResourceScopeAccess.install(ResourceScope::closeWithDiagnostics, Ownership::closeWithDiagnostics);
    }

    private enum State {
        OPEN, TRANSFERRED, CLOSED
    }

    private Deque<AutoCloseable> resources = new ArrayDeque<>();
    private State state = State.OPEN;
    private final NamedDataPools dataPools;
    private final ScopedState sharedState;

    public ResourceScope() {
        this(NamedDataPools.empty());
    }

    public ResourceScope(NamedDataPools dataPools) {
        this(dataPools, ScopedState.EMPTY);
    }

    public ResourceScope(NamedDataPools dataPools, ScopedState sharedState) {
        this.dataPools = Objects.requireNonNull(dataPools, "dataPools");
        this.sharedState = Objects.requireNonNull(sharedState, "sharedState");
    }

    ScopedState sharedState() {
        return sharedState;
    }

    NamedDataPools dataPools() {
        return dataPools;
    }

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
        closeAndThrow(false);
    }

    private void closeAndThrow(boolean owner) throws Exception {
        var failures = new CleanupFailures();
        var closing = detach(owner);
        failures.captureInterrupt();
        try {
            close(closing, failures, error -> {
            });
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

    private void closeWithDiagnostics(CleanupFailures failures, Consumer<Error> onFatal) {
        Objects.requireNonNull(failures, "failures");
        Objects.requireNonNull(onFatal, "onFatal");
        close(detach(false), failures, onFatal);
    }

    /** The run's exclusive right to close a transferred scope. */
    public final class Ownership implements AutoCloseable {
        private Ownership() {
        }

        @Override
        public void close() throws Exception {
            closeAndThrow(true);
        }

        private void closeWithDiagnostics(CleanupFailures failures, Consumer<Error> onFatal) {
            Objects.requireNonNull(failures, "failures");
            Objects.requireNonNull(onFatal, "onFatal");
            ResourceScope.close(detach(true), failures, onFatal);
        }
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

    private static void close(Deque<AutoCloseable> closing, CleanupFailures failures, Consumer<Error> onFatal) {
        while (!closing.isEmpty()) {
            failures.closeResource(closing.pop(), onFatal);
        }
    }
}
