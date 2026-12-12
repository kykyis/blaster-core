package io.blaster.core.lifecycle;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Objects;
import java.util.function.BiConsumer;

import io.blaster.api.data.NamedDataPools;
import io.blaster.api.state.ScopedState;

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

    /**
     * Closes each resource in reverse registration order and reports its result
     * synchronously outside the scope lock. The second argument is null on success.
     * The observer owns resource failures and interrupt handling. If it throws,
     * remaining resources still close before the first observer failure is rethrown.
     * Later failures other than the first instance are suppressed in encounter order.
     */
    public void closeWith(BiConsumer<AutoCloseable, Throwable> observer) {
        closeWith(false, observer);
    }

    private void closeWith(boolean owner, BiConsumer<AutoCloseable, Throwable> observer) {
        Objects.requireNonNull(observer, "observer");
        var closing = detach(owner);

        try {
            while (!closing.isEmpty()) {
                closeAndReport(closing.pop(), observer);
            }
        } catch (Throwable first) {
            // Keep the original catch parameter for precise rethrow, even for checked failures.
            while (!closing.isEmpty()) {
                try {
                    closeAndReport(closing.pop(), observer);
                } catch (Throwable later) {
                    if (later != first) {
                        first.addSuppressed(later);
                    }
                }
            }

            throw first;
        }
    }

    private static void closeAndReport(AutoCloseable resource, BiConsumer<AutoCloseable, Throwable> observer) {
        var failure = closeResource(resource);
        observer.accept(resource, failure);
    }

    private static Throwable closeResource(AutoCloseable resource) {
        try {
            resource.close();
            return null;
        } catch (Throwable failure) {
            return failure;
        }
    }

    private void closeAndThrow(boolean owner) throws Exception {
        var closing = detach(owner);
        var failures = new ArrayList<Throwable>();
        boolean interrupted = Thread.interrupted();

        try {
            while (!closing.isEmpty()) {
                var failure = closeResource(closing.pop());
                if (failure != null) {
                    failures.add(failure);
                    interrupted |= failure instanceof InterruptedException;
                }
                interrupted |= Thread.interrupted();
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        if (failures.isEmpty()) {
            return;
        }

        var first = failures.getFirst();
        for (var failure : failures.subList(1, failures.size())) {
            if (failure != first) {
                first.addSuppressed(failure);
            }
        }

        if (first instanceof Error error) {
            throw error;
        }
        throw (Exception) first;
    }

    /** The run's exclusive right to close a transferred scope. */
    public final class Ownership implements AutoCloseable {
        private Ownership() {
        }

        @Override
        public void close() throws Exception {
            closeAndThrow(true);
        }

        /** Applies the same reporting contract as {@link ResourceScope#closeWith} after handoff. */
        public void closeWith(BiConsumer<AutoCloseable, Throwable> observer) {
            ResourceScope.this.closeWith(true, observer);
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
}
