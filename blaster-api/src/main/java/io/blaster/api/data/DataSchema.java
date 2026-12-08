package io.blaster.api.data;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Column definitions in record order, with a stable index for name-based reads. */
public final class DataSchema {
    public record Column(String name, DataType type, boolean nullable) {
        public Column {
            if (Objects.requireNonNull(name, "name").isBlank()) {
                throw new IllegalArgumentException("Column name must not be blank");
            }
            Objects.requireNonNull(type, "type");
        }

        public Column(String name, DataType type) {
            this(name, type, false);
        }
    }

    private final List<Column> columns;
    private final Map<String, Integer> indices;

    public DataSchema(List<Column> columns) {
        this.columns = List.copyOf(columns);
        var index = new HashMap<String, Integer>();
        for (int i = 0; i < this.columns.size(); i++) {
            var name = this.columns.get(i).name();
            if (index.putIfAbsent(name, i) != null) {
                throw new IllegalArgumentException("Duplicate column: " + name);
            }
        }
        indices = Map.copyOf(index);
    }

    public List<Column> columns() {
        return columns;
    }

    public Column column(String name) {
        return columns.get(indexOf(name));
    }

    int indexOf(String name) {
        var index = indices.get(Objects.requireNonNull(name, "name"));
        if (index == null) {
            throw new IllegalArgumentException("Unknown column: " + name);
        }
        return index;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof DataSchema that && columns.equals(that.columns);
    }

    @Override
    public int hashCode() {
        return columns.hashCode();
    }
}
