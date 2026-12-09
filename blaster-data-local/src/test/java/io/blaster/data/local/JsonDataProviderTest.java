package io.blaster.data.local;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.spi.data.SourceReadException;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JsonDataProviderTest {
    private static final DataSchema SCHEMA = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));
    private static final JsonDataProvider.Settings SETTINGS = new JsonDataProvider.Settings(Path.of("rows.json"));

    @Test
    void deliversFirstRowBeforeReadingTheTail() throws Exception {
        var input = new ByteArrayInputStream("[{\"id\":1},  ".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public synchronized int read(byte[] bytes, int offset, int length) {
                if (available() == 0) {
                    throw new AssertionError("Read past the first record");
                }
                return super.read(bytes, offset, length);
            }
        };
        try (var cursor = JsonDataProvider.open(SETTINGS, SCHEMA, input)) {
            assertEquals(1, cursor.read().orElseThrow().getLong("id"));
        }
    }

    @Test
    void rejectsMalformedRowsAndTailWithSafePositions() throws Exception {
        for (var bad : List.of("{\"id\":1,\"id\":2}]", "{\"id\":{}}]", "{\"id\":\"sensitive\"}]",
                "{\"sensitive\":2}]", "{\"id\":2", "{\"id\":2}] true")) {
            try (var cursor = JsonDataProvider.open(SETTINGS, SCHEMA, new ByteArrayInputStream(
                    ("[{\"id\":1},\n" + bad).getBytes(StandardCharsets.UTF_8)))) {
                assertEquals(1, cursor.read().orElseThrow().getLong("id"));
                if (bad.endsWith("true")) {
                    assertTrue(cursor.read().isPresent());
                }
                var failure = assertThrows(SourceReadException.class, cursor::read);
                assertEquals(2L, failure.diagnostic().line());
                assertFalse(failure.toString().contains("sensitive"));
            }
        }
        try (var cursor = JsonDataProvider.open(SETTINGS, SCHEMA, new ByteArrayInputStream(new byte[]{'[', ']'}))) {
            assertTrue(cursor.read().isEmpty());
            assertTrue(cursor.read().isEmpty());
        }
    }
}
