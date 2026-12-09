package io.blaster.api.state;

import java.util.Objects;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataType;

/** The immutable values allowed in shared state. */
public record StateType<T>(Class<T> type, boolean nullable) {
    public StateType {
        Objects.requireNonNull(type, "type");
        if (type != DataRow.class
                && java.util.Arrays.stream(DataType.values()).noneMatch(t -> t.valueClass() == type)) {
            throw new IllegalArgumentException("Unsupported shared state type: " + type.getTypeName());
        }
    }

    public static <T> StateType<T> of(Class<T> type) {
        return new StateType<>(type, false);
    }

    public T checked(T value) {
        if (value == null && !nullable) {
            throw new IllegalArgumentException("This state type does not allow null");
        }
        return type.cast(value);
    }
}
