package io.blaster.spi.data;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

/** Data providers indexed by their stable IDs. Discovery instantiates only provider metadata. */
public final class DataProviderCatalog {
    private final Map<String, DataProvider<?>> providers;

    private DataProviderCatalog(Map<String, DataProvider<?>> providers) {
        this.providers = Map.copyOf(providers);
    }

    public static DataProviderCatalog of(DataProvider<?>... providers) {
        var index = new LinkedHashMap<String, DataProvider<?>>();
        for (var provider : providers) {
            add(index, provider);
        }
        return new DataProviderCatalog(index);
    }

    public static DataProviderCatalog discover(ClassLoader loader, DataProvider<?>... explicit) {
        var index = new LinkedHashMap<String, DataProvider<?>>();
        for (var provider : explicit) {
            add(index, provider);
        }
        try {
            for (DataProvider<?> provider : ServiceLoader.load(DataProvider.class, loader)) {
                add(index, provider);
            }
        } catch (ServiceConfigurationError | LinkageError failure) {
            throw new IllegalStateException("Cannot discover data providers", failure);
        }
        return new DataProviderCatalog(index);
    }

    public DataProvider<?> require(String id) {
        var provider = providers.get(id);
        if (provider == null) {
            throw new IllegalArgumentException("Unknown data provider ID: " + id);
        }
        return provider;
    }

    private static void add(Map<String, DataProvider<?>> index, DataProvider<?> provider) {
        var id = Objects.requireNonNull(provider, "provider").id();
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Data provider ID is required: " + provider.getClass().getName());
        }
        if (index.putIfAbsent(id, provider) != null) {
            throw new IllegalArgumentException("Duplicate data provider ID: " + id);
        }
    }
}
