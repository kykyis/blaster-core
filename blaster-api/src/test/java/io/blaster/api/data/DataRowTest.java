package io.blaster.api.data;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static io.blaster.api.data.DataType.BOOLEAN;
import static io.blaster.api.data.DataType.DECIMAL;
import static io.blaster.api.data.DataType.INSTANT;
import static io.blaster.api.data.DataType.LONG;
import static io.blaster.api.data.DataType.STRING;
import static org.junit.jupiter.api.Assertions.*;

class DataRowTest {
    @Test
    void providesPrimitiveReadsWithExplicitNullTypeAndDecimalRangeChecks() {
        var schema = new DataSchema(List.of(new DataSchema.Column("count", LONG, true),
                new DataSchema.Column("valid", BOOLEAN), new DataSchema.Column("amount", DECIMAL)));
        var row = DataRow.of(schema, 13L, false, new BigDecimal("0.1"));
        assertEquals(13L, row.getLong("count"));
        assertFalse(row.getBoolean("valid"));
        assertEquals(0.1, row.getDouble("amount"));
        assertThrows(IllegalArgumentException.class, () -> row.getDouble("count"));
        var outside = DataRow.of(schema, null, true, new BigDecimal("1e400"));
        assertThrows(IllegalStateException.class, () -> outside.getLong("count"));
        assertThrows(IllegalArgumentException.class, () -> outside.getDouble("amount"));
    }

    @Test
    void preservesDeclaredOrderTypesAndNullableValuesWithoutSharingMutableInput() {
        var columns = new ArrayList<>(
                List.of(new DataSchema.Column("id", LONG), new DataSchema.Column("label", STRING, true),
                        new DataSchema.Column("price", DECIMAL), new DataSchema.Column("ready", BOOLEAN),
                        new DataSchema.Column("key", DataType.UUID), new DataSchema.Column("time", INSTANT)));
        var schema = new DataSchema(columns);
        var id = UUID.randomUUID();
        var values = new ArrayList<>(Arrays.asList(42, null, new BigDecimal("19.75"), true, id, Instant.EPOCH));
        var row = new DataRow(schema, values);
        columns.clear();
        values.clear();
        assertEquals(42L, row.get("id", Long.class));
        assertNull(row.get("label", String.class));
        assertEquals(new BigDecimal("19.75"), row.get("price"));
        assertEquals(true, row.get("ready"));
        assertEquals(id, row.get("key"));
        assertEquals(Instant.EPOCH, row.get("time"));
        assertThrows(UnsupportedOperationException.class, () -> row.values().clear());
        assertThrows(IllegalArgumentException.class, () -> row.get("id", String.class));
        assertThrows(IllegalArgumentException.class, () -> row.get("missing"));
    }

    @Test
    void rejectsDuplicateColumnsNullOutsideItsSchemaAndInexactIntegers() {
        var column = new DataSchema.Column("n", LONG);
        var schema = new DataSchema(List.of(column));
        assertThrows(IllegalArgumentException.class, () -> new DataSchema(List.of(column, column)));
        assertThrows(IllegalArgumentException.class, () -> DataRow.of(schema, (Object) null));
        assertThrows(IllegalArgumentException.class, () -> DataRow.of(schema, "123"));
        assertThrows(IllegalArgumentException.class, () -> DataRow.of(schema, Long.MAX_VALUE, 1));
        assertThrows(IllegalArgumentException.class,
                () -> DataRow.of(schema, BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE)));
        assertEquals(Long.MAX_VALUE, DataRow.of(schema, BigInteger.valueOf(Long.MAX_VALUE)).get("n"));
    }
}
