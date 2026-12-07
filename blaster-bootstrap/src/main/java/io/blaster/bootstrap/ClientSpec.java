package io.blaster.bootstrap;

import java.util.Objects;

public record ClientSpec<C, S>(String name, String providerId, Class<C> clientType, S settings) {
    public ClientSpec {
        requireName(name, "Client name");
        requireName(providerId, "Provider ID");
        Objects.requireNonNull(clientType, "clientType");
        Objects.requireNonNull(settings, "settings");
    }

    private static void requireName(String value, String label) {
        if (Objects.requireNonNull(value, label).isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
    }
}
