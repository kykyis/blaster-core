package io.blaster.bootstrap;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

import io.blaster.spi.Codec;
import io.blaster.spi.CodecException;
import io.blaster.spi.CodecException.Reason;
import io.blaster.spi.CodecProvider;
import io.blaster.spi.CodecResolver;

public final class CodecCatalog implements CodecResolver {
    private final Map<String, CodecProvider> providers;

    private CodecCatalog(Iterable<CodecProvider> services) {
        var index = new LinkedHashMap<String, CodecProvider>();
        for (var provider : services) {
            var id = providerId(provider);
            if (index.putIfAbsent(id, provider) != null) {
                throw new IllegalArgumentException("Duplicate codec ID: " + id);
            }
        }

        providers = Map.copyOf(index);
    }

    private static String providerId(CodecProvider provider) {
        String id;
        try {
            id = provider.id();
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            throw new IllegalArgumentException("Cannot read codec ID");
        }

        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Missing codec ID");
        }

        return id;
    }

    public static CodecCatalog discover(ClassLoader loader) {
        try {
            return new CodecCatalog(ServiceLoader.load(CodecProvider.class, loader));
        } catch (ServiceConfigurationError | LinkageError failure) {
            throw new IllegalArgumentException("Cannot discover codecs");
        }
    }

    public static CodecCatalog of(CodecProvider... providers) {
        return new CodecCatalog(List.of(providers));
    }

    @Override
    public <T> Codec<T> require(String id, Class<T> type, int maxInputBytes, int maxOutputBytes) {
        if (id == null || !providers.containsKey(id)) {
            throw new IllegalArgumentException("Unknown codec ID: " + id);
        }

        Codec.Format<T> format;
        try {
            format = providers.get(id).format(type);
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            throw new CodecException(id, Reason.CONFIGURATION);
        }

        if (format == null || format.type() != type) {
            throw new CodecException(id, Reason.TYPE);
        }

        return new Codec<>(id, format, maxInputBytes, maxOutputBytes);
    }
}
