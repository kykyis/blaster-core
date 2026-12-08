package io.blaster.api.data;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;

public enum DataType {
    STRING(String.class),
    LONG(Long.class),
    DECIMAL(BigDecimal.class),
    BOOLEAN(Boolean.class),
    UUID(java.util.UUID.class),
    INSTANT(Instant.class);

    private final Class<?> valueClass;

    DataType(Class<?> valueClass) {
        this.valueClass = valueClass;
    }

    public Class<?> valueClass() {
        return valueClass;
    }

    Object normalize(Object value) {
        if (valueClass.isInstance(value)) {
            return value;
        }
        if (this == LONG) {
            if (value instanceof BigInteger integer) {
                return integer.longValueExact();
            }
            if (value instanceof Short || value instanceof Integer || value instanceof Byte) {
                return ((Number) value).longValue();
            }
        }
        throw new IllegalArgumentException("Expected " + name());
    }
}
