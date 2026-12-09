package io.blaster.data.local;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import io.blaster.api.data.DataSchema;
import io.blaster.spi.data.DataSeed;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GeneratorDataProviderTest {
    private static final DataSeed SEED = new DataSeed(91, "pool", "TEST");

    @Test
    void integersAreBoundedRepeatableAndIsolated() throws Exception {
        var settings = new GeneratorDataProvider.Integers(Long.MIN_VALUE, -2, null);
        var rows = read(settings, SEED, 64);
        assertEquals(rows, read(settings, SEED, 64));
        assertNotEquals(rows, read(settings, new DataSeed(91, "other", "TEST"), 64));
        assertNotEquals(rows, read(settings, new DataSeed(91, "pool", "other"), 64));
        assertTrue(rows.stream().allMatch(row -> (long) row < -2));
        assertEquals(List.of(Long.MAX_VALUE - 1), read(
                new GeneratorDataProvider.Integers(Long.MAX_VALUE - 1, Long.MAX_VALUE, 9L), SEED, 1));
    }

    @Test
    void decimalsKeepExactTicksAndScale() throws Exception {
        var settings = new GeneratorDataProvider.Decimals(new BigDecimal("-0.02"), new BigDecimal("0.00"), 2, null);
        var rows = read(settings, SEED, 64);
        assertEquals(rows, read(settings, SEED, 64));
        assertEquals(Set.of(new BigDecimal("-0.02"), new BigDecimal("-0.01")), Set.copyOf(rows));
        assertThrows(IllegalArgumentException.class, () -> new GeneratorDataProvider.Decimals(
                new BigDecimal("-0.001"), BigDecimal.ONE, 2, null));
        assertThrows(IllegalArgumentException.class, () -> new GeneratorDataProvider.Decimals(
                BigDecimal.ZERO, new BigDecimal("9223372036854775808"), 0, null));
    }

    private static List<Object> read(GeneratorDataProvider.Settings settings, DataSeed seed, int count) throws Exception {
        var schema = new DataSchema(List.of(new DataSchema.Column("value", settings.type())));
        var result = new ArrayList<>();
        try (var cursor = new GeneratorDataProvider().open(settings, schema, seed)) {
            for (int i = 0; i < count; i++) {
                cursor.read().ifPresent(row -> result.add(row.get("value")));
            }
        }
        return result;
    }
}
