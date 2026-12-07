package io.blaster.core.internal.lifecycle;

import java.util.function.Consumer;

import io.blaster.core.lifecycle.Lifecycle;
import io.blaster.core.lifecycle.ResourceScope;

import static io.blaster.api.Failure.Phase.TEARDOWN;

public final class LifecycleScope<C, R> {
    private final C context;
    private final Lifecycle<C, R> lifecycle;
    private final ResourceScope resources;
    private boolean prepared;
    private boolean closed;

    public LifecycleScope(C context, Lifecycle<C, R> lifecycle, ResourceScope resources) {
        this.context = context;
        this.lifecycle = lifecycle;
        this.resources = resources;
    }

    public void prepare() throws Exception {
        lifecycle.setup().run(context);
        prepared = true;
    }

    public void close(R result, CleanupFailures failures, Consumer<Error> onFatal) {
        if (closed) {
            return;
        }
        closed = true;
        if (prepared) {
            try {
                lifecycle.teardown().run(context, result);
            } catch (Throwable failure) {
                failures.add(TEARDOWN, failure);
                if (failure instanceof Error error && !(error instanceof AssertionError)) {
                    onFatal.accept(error);
                }
            } finally {
                failures.captureInterrupt();
            }
        }
        resources.drain(resource -> failures.closeResource(resource, onFatal));
    }
}
