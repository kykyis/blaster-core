package io.blaster.data.local;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataProvider;

public final class InMemoryDataProvider implements DataProvider<InMemoryDataProvider.Settings> {
    public record Settings(List<DataRow> rows) {
        public Settings {
            rows = List.copyOf(rows);
        }
    }

    @Override
    public String id() {
        return "memory";
    }

    @Override
    public Class<Settings> settingsType() {
        return Settings.class;
    }

    @Override
    public Set<Capability> capabilities() {
        return Set.of(Capability.CURSOR, Capability.FINITE);
    }

    @Override
    public DataCursor open(Settings settings, DataSchema schema) {
        var rows = settings.rows().iterator();
        return new DataCursor() {
            private boolean closed;

            @Override
            public Optional<DataRow> read() {
                if (closed) {
                    throw new IllegalStateException("Data cursor is closed");
                }
                if (!rows.hasNext()) {
                    return Optional.empty();
                }
                var row = rows.next();
                if (!schema.equals(row.schema())) {
                    throw new IllegalArgumentException("Data row schema differs from the declared source schema");
                }
                return Optional.of(row);
            }

            @Override
            public void close() {
                closed = true;
            }
        };
    }
}
