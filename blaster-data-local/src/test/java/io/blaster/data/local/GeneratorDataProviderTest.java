package io.blaster.data.local;

import java.util.ArrayList;
import java.util.List;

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
