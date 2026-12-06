package io.blaster.core;

import java.util.function.Consumer;

import static io.blaster.api.Failure.Phase.TEARDOWN;

final class LifecycleScope<C, R> {
    private final C context;
    private final Lifecycle<C, R> lifecycle;
    private final ResourceScope resources;
    private boolean prepared;
    private boolean closed;

    LifecycleScope(C context, Lifecycle<C, R> lifecycle, ResourceScope resources) {
        this.context = context;
        this.lifecycle = lifecycle;
        this.resources = resources;
    }

    void prepare() throws Exception {
        lifecycle.setup().run(context);
        prepared = true;
    }

    void close(R result, CleanupFailures failures, Consumer<Error> onFatal) {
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
        resources.close(failures, onFatal);
    }
}
