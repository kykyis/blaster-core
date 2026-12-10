package io.blaster.data.local;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.spi.data.DataProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileProviderCursorTest {
    private static final DataSchema SCHEMA = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));

    @TempDir
    Path temp;

    @Test
    void csvCursorsReadIndependently() throws Exception {
        var path = Files.writeString(temp.resolve("rows.csv"), "id\n1\n2\n");
        assertIndependentCursors(new CsvDataProvider(), new CsvDataProvider.Settings(path));
    }

    @Test
    void jsonCursorsReadIndependently() throws Exception {
        var path = Files.writeString(temp.resolve("rows.json"), "[{\"id\":1},{\"id\":2}]");
        assertIndependentCursors(new JsonDataProvider(), new JsonDataProvider.Settings(path));
    }

    private static <S> void assertIndependentCursors(DataProvider<S> provider, S settings) throws Exception {
        provider.validate(settings, SCHEMA);
        try (var second = provider.open(settings, SCHEMA)) {
            try (var first = provider.open(settings, SCHEMA)) {
                assertEquals(1, first.read().orElseThrow().getLong("id"));
                assertEquals(1, second.read().orElseThrow().getLong("id"));
            }
            assertEquals(2, second.read().orElseThrow().getLong("id"));
            assertTrue(second.read().isEmpty());
        }
    }
}
