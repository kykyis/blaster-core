package io.blaster.core.run.result;

import java.util.Objects;

/** Static protocol kind and action name. Never include request data or user identifiers. */
public record OperationKey(String kind, String name) {
    public OperationKey {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(name, "name");
    }
}
