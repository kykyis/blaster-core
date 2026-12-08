package io.blaster.api.context;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Variables owned by one virtual user and accessed on its thread. */
public final class UserVariables {
    private final Local local = new Local();

    public Local local() {
        return local;
    }

    public record Value<T>(boolean present, T value) {
    }

    public static final class Local {
        private record Entry(Class<?> type, Object value) {
        }

        private final Map<String, Entry> values = new HashMap<>();

        public <T> Value<T> get(String key, Class<T> type) {
            var entry = entry(key, type);
            return entry == null ? new Value<>(false, null) : new Value<>(true, type.cast(entry.value()));
        }

        public <T> void put(String key, Class<T> type, T value) {
            entry(key, type);
            values.put(key, new Entry(type, type.cast(value)));
        }

        public boolean remove(String key) {
            return values.remove(validateKey(key)) != null;
        }

        public void clear() {
            values.clear();
        }

        private Entry entry(String key, Class<?> type) {
            Objects.requireNonNull(type, "type");
            if (type.isPrimitive()) {
                throw new IllegalArgumentException("Variable type must be a reference type: " + type.getTypeName());
            }
            var entry = values.get(validateKey(key));
            if (entry != null && !entry.type().equals(type)) {
                throw new IllegalArgumentException("Variable '" + key + "' has type " + entry.type().getTypeName()
                        + ", requested " + type.getTypeName());
            }
            return entry;
        }

        private static String validateKey(String key) {
            if (Objects.requireNonNull(key, "key").isBlank()) {
                throw new IllegalArgumentException("Variable key must not be blank");
            }
            return key;
        }
    }
}
