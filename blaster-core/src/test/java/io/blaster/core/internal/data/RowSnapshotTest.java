package io.blaster.core.internal.data;

import java.util.List;
import java.util.Optional;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.spi.data.DataCursor;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RowSnapshotTest {
    private final DataSchema schema = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));
    private final DataRow row = DataRow.of(schema, 42);

    @Test
    void closesTheCursorAndStopsAtEachLimit() throws Exception {
        var tooMany = new Cursor(10);
        assertThrows(IllegalStateException.class, () -> RowSnapshot.load("fixture", tooMany, schema, 2, 1000));
        assertEquals(3, tooMany.reads);
        assertEquals(1, tooMany.closes);

        var tooWide = new Cursor(1);
        assertThrows(IllegalStateException.class, () -> RowSnapshot.load("fixture", tooWide, schema, 10, 7));
        assertEquals(1, tooWide.closes);

        var empty = new Cursor(0);
        assertEquals(List.of(), RowSnapshot.load("fixture", empty, schema, 1, 8));
        assertEquals(1, empty.closes);

        var one = new Cursor(1);
        var snapshot = RowSnapshot.load("fixture", one, schema, 1, 8);
        assertEquals(List.of(row), snapshot);
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        assertEquals(1, one.closes);
    }

    private final class Cursor implements DataCursor {
        private final int rows;
        private int reads;
        private int closes;

        private Cursor(int rows) {
            this.rows = rows;
        }

        public Optional<DataRow> read() {
            return ++reads <= rows ? Optional.of(row) : Optional.empty();
        }

        public void close() {
            closes++;
        }
    }
}
