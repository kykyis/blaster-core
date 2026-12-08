package io.blaster.api.context;

import java.util.Map;
import java.util.Objects;

/** Immutable lookup of the clients bound to one run. */
public final class NamedClients {
    private static final NamedClients EMPTY = new NamedClients(Map.of());
    private final Map<String, ?> clients;

    public NamedClients(Map<String, ?> clients) {
        this.clients = Map.copyOf(clients);
    }

    public static NamedClients empty() {
        return EMPTY;
    }

    public <T> T require(String name, Class<T> type) {
        Objects.requireNonNull(type, "type");
        Object client = clients.get(Objects.requireNonNull(name, "name"));
        if (client == null) {
            throw new IllegalArgumentException("Unknown client: " + name);
        }
        if (!type.isInstance(client)) {
            throw new IllegalArgumentException("Client '" + name + "' is " + client.getClass().getName()
                    + ", requested " + type.getName());
        }
        return type.cast(client);
    }
}
