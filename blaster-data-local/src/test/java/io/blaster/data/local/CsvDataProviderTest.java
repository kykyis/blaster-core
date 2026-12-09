package io.blaster.data.local;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class CsvDataProviderTest {
    @TempDir
    Path temp;
    private final CsvDataProvider provider = new CsvDataProvider();
    private final DataSchema schema = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG),
            new DataSchema.Column("text", DataType.STRING, true)));

    @Test
    void streamsBomQuotesBothLineEndingsAndMultilineFieldsWithCustomDelimiter() throws Exception {
        var file = write("\uFEFFid;text\r\n1;\"a;\"\"b\"\r\n2;\"first\nsecond\"\n3;  \n4;\n");
        try (var cursor = provider.open(new CsvDataProvider.Settings(file, ';', 512, 64), schema)) {
            var first = cursor.read().orElseThrow();
            assertEquals(1, first.getLong("id"));
            assertEquals("a;\"b", first.get("text"));
            assertEquals("first\nsecond", cursor.read().orElseThrow().get("text"));
            assertEquals("  ", cursor.read().orElseThrow().get("text"));
            assertEquals("", cursor.read().orElseThrow().get("text"));
            assertTrue(cursor.read().isEmpty());
        }
    }

    @Test
    void rejectsDuplicateHeadersWrongColumnsInvalidValuesAndMissingFieldsWithoutLeakingData() throws Exception {
        assertTrue(assertThrows(IOException.class,
                () -> provider.open(new CsvDataProvider.Settings(write("id,id\n")), schema)).getMessage()
                .contains("header"));
        assertTrue(assertThrows(IOException.class,
                () -> provider.open(new CsvDataProvider.Settings(write("text,id\n")), schema)).getMessage()
                .contains("header field id"));
        try (var cursor = provider.open(new CsvDataProvider.Settings(write("id,text\nprivate,value\n")), schema)) {
            var invalid = assertThrows(IOException.class, cursor::read);
            assertTrue(invalid.getMessage().contains("field id"));
            assertFalse(invalid.getMessage().contains("private"));
        }
        try (var cursor = provider.open(new CsvDataProvider.Settings(write("id,text\n1\n")), schema)) {
            assertTrue(assertThrows(IOException.class, cursor::read).getMessage().contains("field text"));
        }
    }

    @Test
    void returnsTheFirstRecordBeforeReachingTheInputLimitAndChecksTheDecodedRowLimit() throws Exception {
        var file = write("id,text\n1,ok\n2,\"" + "a".repeat(10_000) + "\"\n");
        try (var cursor = provider.open(new CsvDataProvider.Settings(file, ',', 512, 64), schema)) {
            assertEquals("ok", cursor.read().orElseThrow().get("text"));
            assertTrue(assertThrows(IOException.class, cursor::read).getMessage().contains("byte limit"));
        }
        try (var cursor = provider.open(new CsvDataProvider.Settings(file, ',', 20_000, 32), schema)) {
            assertEquals(1, cursor.read().orElseThrow().getLong("id"));
            assertTrue(assertThrows(IOException.class, cursor::read).getMessage().contains("character limit"));
        }
        var exact = write("id,text\n1,a\n");
        try (var cursor = provider.open(new CsvDataProvider.Settings(exact, ',', Files.size(exact), 64), schema)) {
            assertEquals("a", cursor.read().orElseThrow().get("text"));
            assertTrue(cursor.read().isEmpty());
        }
    }

    private Path write(String text) throws IOException {
        return Files.writeString(temp.resolve("fixture.csv"), text);
    }
}
