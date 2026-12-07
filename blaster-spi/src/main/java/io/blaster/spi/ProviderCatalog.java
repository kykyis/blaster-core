package io.blaster.spi;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

public final class ProviderCatalog {
    private final Map<String, ProtocolProvider<?, ?>> providers;

    private ProviderCatalog(Map<String, ProtocolProvider<?, ?>> providers) {
        this.providers = Map.copyOf(providers);
    }

    public static ProviderCatalog discover(ClassLoader loader) {
        var providers = new LinkedHashMap<String, ProtocolProvider<?, ?>>();
        try {
            for (ProtocolProvider<?, ?> provider : ServiceLoader.load(ProtocolProvider.class, loader)) {
                add(providers, provider);
            }
        } catch (ServiceConfigurationError | LinkageError failure) {
            throw new IllegalStateException("Cannot discover " + ProtocolProvider.class.getName() + ": "
                    + failure.getMessage(), failure);
        }
        return new ProviderCatalog(providers);
    }

    public static ProviderCatalog of(ProtocolProvider<?, ?>... providers) {
        var indexed = new LinkedHashMap<String, ProtocolProvider<?, ?>>();
        for (var provider : providers) {
            add(indexed, provider);
        }
        return new ProviderCatalog(indexed);
    }

    public ProtocolProvider<?, ?> require(String id) {
        var provider = providers.get(id);
        if (provider == null) {
            throw new IllegalArgumentException("Unknown " + ProtocolProvider.class.getSimpleName() + " ID: " + id);
        }
        return provider;
    }

    private static void add(Map<String, ProtocolProvider<?, ?>> providers, ProtocolProvider<?, ?> provider) {
        String id;
        try {
            id = provider.id();
        } catch (RuntimeException | LinkageError failure) {
            throw new IllegalStateException("Cannot read " + ProtocolProvider.class.getSimpleName()
                    + " ID from " + provider.getClass().getName(), failure);
        }
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Missing protocol provider ID for " + provider.getClass().getName());
        }
        var previous = providers.putIfAbsent(id, provider);
        if (previous != null) {
            throw new IllegalArgumentException("Duplicate protocol provider ID '" + id + "': "
                    + previous.getClass().getName() + " and " + provider.getClass().getName());
        }
    }
}
