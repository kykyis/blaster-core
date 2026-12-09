package io.blaster.spi.data;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import io.blaster.api.data.DataSchema;

/** A source adapter with typed settings and separate validation and cursor ownership. */
public interface DataProvider<S> {
    enum Capability {
        CURSOR, FINITE
    }

    String id();

    Class<S> settingsType();

    Set<Capability> capabilities();

    /** Capabilities of a particular validated configuration. */
    default Set<Capability> capabilities(S settings) {
        return capabilities();
    }

    /** Opens in a stable logical seed scope. */
    default DataCursor open(S settings, DataSchema schema, DataSeed seed) throws Exception {
        return open(settings, schema);
    }

    /** Validates settings and schema without acquiring resources or reading source records. */
    default void validate(S settings, DataSchema schema) {
    }

    /** Converts validated file settings without opening the source. */
    default S decodeFileSettings(FileSettings settings) {
        throw new UnsupportedOperationException("Provider does not support file settings");
    }

    /** Reports a rejected field without retaining its input or the original exception. */
    final class FileSettingException extends IllegalArgumentException {
        private final String field;

        public FileSettingException(String field) {
            super("Invalid data source setting");
            this.field = field;
        }

        public String field() {
            return field;
        }
    }

    record FileSettings(Path baseDirectory, Map<String, Object> fields, Set<String> sensitiveFields) {
        public FileSettings {
            fields = Map.copyOf(fields);
            sensitiveFields = Set.copyOf(sensitiveFields);
        }

        @Override
        public String toString() {
            return "DataProvider.FileSettings";
        }
    }

    /** Opens a fresh cursor. The provider rolls back any resources acquired by a failed open. */
    DataCursor open(S settings, DataSchema schema) throws Exception;
}
