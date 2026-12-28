package io.blaster.spi;

import java.util.Objects;

/** A client and the resource cleanup owned by its lifecycle scope. */
public record ClientHandle<C>(C client, AutoCloseable cleanup) implements AutoCloseable {
    public ClientHandle {
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(cleanup, "cleanup");
    }

    @Override
    public void close() throws Exception {
        cleanup.close();
    }
}
