package io.blaster.config;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;

import io.blaster.bootstrap.ClientSpec;
import io.blaster.http.client.HttpClient;
import io.blaster.http.client.HttpClientSettings;

/** Resource-free mappings for the built-in HTTP client and registered protocol extensions. */
final class ClientSettingsMappers {
    private final Map<String, ClientSettingsMapper> mappings;

    ClientSettingsMappers() {
        var registered = new LinkedHashMap<String, ClientSettingsMapper>();
        register(registered, new Http());
        ServiceLoader.load(ClientSettingsMapper.class).forEach(mapper -> register(registered, mapper));
        mappings = Map.copyOf(registered);
    }

    private static void register(Map<String, ClientSettingsMapper> registered, ClientSettingsMapper mapper) {
        var id = mapper.providerId();
        if (id == null || id.isBlank() || registered.putIfAbsent(id, mapper) != null) {
            throw new IllegalStateException("Invalid or duplicate client settings mapper");
        }
    }

    ClientSettingsMapper find(String id) {
        return mappings.get(id);
    }

    private static final class Http implements ClientSettingsMapper {
        @Override
        public String providerId() {
            return "http";
        }

        @Override
        public ClientSpec<?, ?> decode(String name, Map<String, Object> settings, Set<String> sensitiveFields) {
            for (var key : settings.keySet()) {
                if (!key.equals("baseUrl")) {
                    throw new InvalidSetting(key);
                }
            }

            try {
                var url = (String) settings.get("baseUrl");
                if (url == null) {
                    throw new InvalidSetting("baseUrl");
                }
                return new ClientSpec<>(name, providerId(), HttpClient.class, new HttpClientSettings(URI.create(url)));
            } catch (IllegalArgumentException | ClassCastException invalid) {
                throw new InvalidSetting("baseUrl");
            }
        }
    }
}
