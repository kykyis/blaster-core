package io.blaster.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.function.Consumer;

import static io.blaster.api.Failure.Phase.RESOURCE_CLOSE;

/** Owns resources registered during one lifecycle. */
public final class ResourceScope {
    private final Deque<AutoCloseable> resources = new ArrayDeque<>();
    private boolean closed;

    public <T extends AutoCloseable> T register(T resource) {
        if (closed) {
            throw new IllegalStateException("Resource scope is closed");
        }
        resources.push(Objects.requireNonNull(resource, "resource"));
        return resource;
    }

    void close(CleanupFailures failures, Consumer<Error> onFatal) {
        if (closed) {
            return;
        }
        closed = true;
        while (!resources.isEmpty()) {
            try {
                resources.pop().close();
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
