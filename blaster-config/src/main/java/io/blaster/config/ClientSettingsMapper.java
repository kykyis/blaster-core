package io.blaster.config;

import java.util.Map;
import java.util.Set;

import io.blaster.bootstrap.ClientSpec;

/** Maps a protocol's scalar YAML settings to a typed client specification without opening resources. */
public interface ClientSettingsMapper {
    String providerId();

    ClientSpec<?, ?> decode(String name, Map<String, Object> settings, Set<String> sensitiveFields);

    /** Identifies an invalid setting without retaining its value. */
    final class InvalidSetting extends IllegalArgumentException {
        private final String field;

        public InvalidSetting(String field) {
            super("Invalid client setting");
            this.field = field;
        }

        public String field() {
            return field;
        }
    }
}
