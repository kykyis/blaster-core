package io.blaster.api.data;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Immutable values validated against an immutable schema. */
public record DataRow(DataSchema schema, List<?> values) {
    public DataRow {
        Objects.requireNonNull(schema, "schema");
        var columns = schema.columns();
        if (values.size() != columns.size()) {
            throw new IllegalArgumentException("Row width differs from its schema");
        }

        var copy = new ArrayList<Object>(values.size());
        for (int i = 0; i < columns.size(); i++) {
            var column = columns.get(i);
            var value = values.get(i);
            if (value == null) {
                if (!column.nullable()) {
                    throw new IllegalArgumentException("Null is not allowed in column: " + column.name());
                }
                copy.add(null);
                continue;
            }
            try {
                copy.add(column.type().normalize(value));
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                throw new IllegalArgumentException("Value does not fit " + column.type() + " column: " + column.name());
            }
        }
        values = Collections.unmodifiableList(copy);
    }

    public static DataRow of(DataSchema schema, Object... values) {
        return new DataRow(schema, Arrays.asList(values));
    }

    public Object get(String column) {
        return values.get(schema.indexOf(column));
    }

    public <T> T get(String column, Class<T> type) {
        int index = schema.indexOf(column);
        if (!schema.columns().get(index).type().valueClass().equals(type)) {
            throw new IllegalArgumentException("Requested type does not match column: " + column);
        }
        return type.cast(values.get(index));
    }

    public long getLong(String column) {
        return required(column, Long.class);
    }

    public boolean getBoolean(String column) {
        return required(column, Boolean.class);
    }

    /** Converts a decimal to the nearest IEEE 754 double and rejects a non-finite result. */
    public double getDouble(String column) {
        double value = required(column, java.math.BigDecimal.class).doubleValue();
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("Decimal overflows double in column: " + column);
        }
        return value;
    }

    private <T> T required(String column, Class<T> type) {
        var value = get(column, type);
        if (value == null) {
            throw new IllegalStateException("Null value in column: " + column);
        }
        return value;
    }
}
