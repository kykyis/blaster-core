package io.blaster.core.internal.lifecycle;

import java.util.Objects;
import java.util.function.Consumer;

import io.blaster.core.lifecycle.ResourceScope;

/** Gives lifecycle owners access to resource diagnostics without exposing them on the public scopes. */
public final class ResourceScopeAccess {
    @FunctionalInterface
    public interface Close<S> {
        void close(S scope, CleanupFailures failures, Consumer<Error> onFatal);
    }

    private record Closers(Close<ResourceScope> scope, Close<ResourceScope.Ownership> ownership) {
    }

    private static volatile Closers closers;

    private ResourceScopeAccess() {
    }

    // ResourceScope installs these operations during its class initialization, before any scope exists.
    public static synchronized void install(Close<ResourceScope> scope, Close<ResourceScope.Ownership> ownership) {
        if (closers != null) {
            throw new IllegalStateException("Resource scope access is already installed");
        }
        closers = new Closers(Objects.requireNonNull(scope), Objects.requireNonNull(ownership));
    }

    public static void close(ResourceScope scope, CleanupFailures failures, Consumer<Error> onFatal) {
        closers.scope().close(scope, failures, onFatal);
    }

    public static void close(ResourceScope.Ownership ownership, CleanupFailures failures, Consumer<Error> onFatal) {
        closers.ownership().close(ownership, failures, onFatal);
    }
}
