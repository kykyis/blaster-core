package io.blaster.core.run.plan;

import java.util.Objects;

import io.blaster.spi.SessionFactory;

/** One named factory whose lifetime is owned by the run. */
public record UserClient<C>(String name, Class<C> type, SessionFactory<C> factory) {
    public UserClient {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(factory, "factory");
    }
}
