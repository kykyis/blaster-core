package io.blaster.bootstrap;

import java.util.Objects;

import io.blaster.api.data.DataSchema;

/** A reusable source declaration. Each selected pool opens its own cursor. */
public record DataSourceSpec<S>(String name, String providerId, DataSchema schema, S settings) {
    public DataSourceSpec {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(providerId, "providerId");
        Objects.requireNonNull(schema, "schema");
        Objects.requireNonNull(settings, "settings");
    }
}
