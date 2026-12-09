package io.blaster.config;

import java.util.List;

import io.blaster.api.data.DataSchema;
import io.blaster.bootstrap.PoolSpec;
import io.blaster.spi.data.DataProvider.FileSettings;

/** Parsed data declarations. The provider converts source settings during preparation. */
public record DataConfiguration(List<Source> sources, List<PoolSpec> pools) {
    public static final DataConfiguration EMPTY = new DataConfiguration(List.of(), List.of());

    public DataConfiguration {
        sources = List.copyOf(sources);
        pools = List.copyOf(pools);
    }

    public record Source(String name, String provider, DataSchema schema, FileSettings settings) {
    }
}
