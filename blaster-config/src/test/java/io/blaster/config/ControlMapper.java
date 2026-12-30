package io.blaster.config;

import java.util.Map;
import java.util.Set;

import io.blaster.bootstrap.ClientSpec;

public final class ControlMapper implements ClientSettingsMapper {
    @Override
    public String providerId() {
        return "control";
    }

    @Override
    public ClientSpec<?, ?> decode(String name, Map<String, Object> settings, Set<String> sensitiveFields) {
        for (var field : settings.keySet()) {
            if (!field.equals("limit")) {
                throw new InvalidSetting(field);
            }
        }

        if (!(settings.get("limit") instanceof Long limit)) {
            throw new InvalidSetting("limit");
        }

        return new ClientSpec<>(name, providerId(), String.class, Math.toIntExact(limit));
    }
}
