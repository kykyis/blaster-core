package io.blaster.data.local;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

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

    @Test
    void textLengthCountsUnicodeCodePoints() throws Exception {
        var settings = new GeneratorDataProvider.Text("😀", 3, null);
        assertEquals(List.of("😀😀😀"), read(settings, SEED, 1));
        var mixed = new GeneratorDataProvider.Text("a😀", 16, 2L);
        assertEquals(read(mixed, SEED, 4), read(mixed, SEED, 4));
        assertThrows(IllegalArgumentException.class, () -> new GeneratorDataProvider.Text("", 1, null));
        assertThrows(IllegalArgumentException.class, () -> new GeneratorDataProvider.Text("aa", 1, null));
        assertThrows(IllegalArgumentException.class, () -> new GeneratorDataProvider.Text("a", 65_537, null));
    }

    @Test
    void templatesCompileEscapesAndBoundedTokensOnce() throws Exception {
        var settings = new GeneratorDataProvider.Template("😀{{x}}-{digit:3}{alpha:2}", 20L);
        var rows = read(settings, SEED, 4);
        assertEquals(rows, read(settings, SEED, 4));
        for (var row : rows) {
            assertTrue(row.toString().matches("😀[{}]x[{}]-[0-9]{3}[a-zA-Z]{2}"));
        }
        for (var bad : List.of("{x:2}", "{", "}", "{digit:0}", "{alpha:65537}")) {
            assertThrows(IllegalArgumentException.class, () -> new GeneratorDataProvider.Template(bad, null));
        }
    }

    @Test
    void templateDrawsRandomValuesLazilyInTokenOrder() {
        var settings = new GeneratorDataProvider.Template("{digit:2}-{alpha:1}{digit:1}", null);
        var random = new Random(42);
        var reference = new Random(42);
        var values = settings.values(random);

        assertEquals(reference.nextInt(), random.nextInt());
        for (int i = 0; i < 3; i++) {
            var expected = new StringBuilder();
            expected.append("0123456789".charAt(reference.nextInt(10)));
            expected.append("0123456789".charAt(reference.nextInt(10)));
            expected.append('-');
            expected.append("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ".charAt(reference.nextInt(52)));
            expected.append("0123456789".charAt(reference.nextInt(10)));

            assertEquals(expected.toString(), values.get());
        }
    }

    @Test
    void sequenceEndsOnceAtEachOverflowBoundary() throws Exception {
        var down = new GeneratorDataProvider.Sequence(Long.MIN_VALUE + 1, -1);
        assertEquals(List.of(Long.MIN_VALUE + 1, Long.MIN_VALUE), read(down, SEED, 5));
        assertEquals(List.of(Long.MAX_VALUE), read(new GeneratorDataProvider.Sequence(Long.MAX_VALUE, 1), SEED, 5));
        assertThrows(IllegalArgumentException.class, () -> new GeneratorDataProvider.Sequence(0, 0));
    }

    @Test
    void syntheticUuidsAreRepeatableAndSetVersionAndVariant() throws Exception {
        var settings = new GeneratorDataProvider.Uuids(3L);
        var rows = read(settings, SEED, 8);
        assertEquals(rows, read(settings, SEED, 8));
        for (var row : rows) {
            var uuid = UUID.fromString(row.toString());
            assertEquals(4, uuid.version());
            assertEquals(2, uuid.variant());
        }
    }

    @Test
    void instantsUseExactMillisecondTicks() throws Exception {
        var first = Instant.parse("2026-10-25T00:30:00Z");
        var settings = new GeneratorDataProvider.Instants(first, first.plusMillis(1), ZoneId.of("Europe/Berlin"), 6L);

        assertEquals(List.of(first, first), read(settings, SEED, 2));
        assertThrows(IllegalArgumentException.class, () -> new GeneratorDataProvider.Instants(
                first.plusNanos(1), first.plusSeconds(3_600), settings.zone(), null));
    }

    @Test
    void instantsUseTheExplicitDisplayZoneAcrossDaylightSavingTransitions() {
        var first = Instant.parse("2026-10-25T00:30:00Z");
        var second = first.plusSeconds(3_600);
        var settings = new GeneratorDataProvider.Instants(first, first.plusMillis(1), ZoneId.of("Europe/Berlin"), 6L);

        assertEquals(settings.present(first).toLocalDateTime(), settings.present(second).toLocalDateTime());
        assertNotEquals(settings.present(first).getOffset(), settings.present(second).getOffset());
        var spring = Instant.parse("2026-03-29T00:59:59Z");
        assertEquals(1, settings.present(spring).getHour());
        assertEquals(3, settings.present(spring.plusSeconds(1)).getHour());
    }

    private static List<Object> read(GeneratorDataProvider.Settings settings, DataSeed seed, int count)
            throws Exception {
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
