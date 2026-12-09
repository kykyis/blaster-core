package io.blaster.spi.data;

import java.util.List;
import java.util.Optional;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DataBatchTest {
    private final DataRow row = DataRow.of(new DataSchema(List.of()));

    @Test
    void distinguishesShortIntermediateAndFinalBatches() throws Exception {
        var cursor = new DataCursor() {
            private int reads;

            public Optional<DataRow> read() {
                return ++reads <= 3 ? Optional.of(row) : Optional.empty();
            }

            public void close() {
            }
        };
        assertEquals(new DataBatch(List.of(row, row), false), DataBatch.read(cursor, 2));
        assertEquals(new DataBatch(List.of(row), true), DataBatch.read(cursor, 2));
        assertEquals(new DataBatch(List.of(), true), DataBatch.read(cursor, 2));
        assertNotEquals(new DataBatch(List.of(row), false), new DataBatch(List.of(row), true));
        assertThrows(IllegalArgumentException.class, () -> DataBatch.read(cursor, 0));
        assertThrows(IllegalArgumentException.class, () -> DataBatch.read(cursor, DataBatch.MAX_ROWS + 1));
        assertThrows(IllegalArgumentException.class, () -> new DataBatch(List.of(), false));
    }
}
