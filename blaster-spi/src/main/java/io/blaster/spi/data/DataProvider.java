package io.blaster.spi.data;

import java.util.Set;

import io.blaster.api.data.DataSchema;

/** A source adapter with typed settings and separate validation and cursor ownership. */
public interface DataProvider<S> {
    enum Capability { CURSOR, FINITE }

    String id();

    Class<S> settingsType();

    Set<Capability> capabilities();

    /** Capabilities of a particular validated configuration. */
    default Set<Capability> capabilities(S settings) {
        return capabilities();
    }

    /** Opens in a stable logical seed scope. */
    default DataCursor open(S settings, DataSchema schema, DataSeed seed) throws Exception {
        return open(settings, schema);
    }

    /** Validates settings and schema without acquiring resources or reading source records. */
    default void validate(S settings, DataSchema schema) {}

    /** Opens a fresh cursor. The provider rolls back any resources acquired by a failed open. */
    DataCursor open(S settings, DataSchema schema) throws Exception;
}
