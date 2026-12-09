package io.blaster.data.local;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.spi.data.DataProvider.Capability;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InMemoryDataProviderTest {
    private final DataSchema schema = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));
    private final InMemoryDataProvider provider = new InMemoryDataProvider();

    @Test
    void readsTwoRowsThenEofAndClosesTheCursor() throws Exception {
        var first = DataRow.of(schema, 1);
        var second = DataRow.of(schema, 2);
        var cursor = provider.open(new InMemoryDataProvider.Settings(List.of(first, second)), schema);
        try (cursor) {
            assertEquals(Set.of(Capability.CURSOR, Capability.FINITE), provider.capabilities());
            assertEquals(Optional.of(first), cursor.read());
            assertEquals(Optional.of(second), cursor.read());
            assertTrue(cursor.read().isEmpty());
        }
        assertThrows(IllegalStateException.class, cursor::read);
    }

    @Test
    void raisesAReadFailureForAnUnexpectedSchema() throws Exception {
        var different = new DataSchema(List.of(new DataSchema.Column("other", DataType.LONG)));
        var cursor = provider.open(new InMemoryDataProvider.Settings(List.of(DataRow.of(different, 1))), schema);
        try (cursor) {
            assertThrows(IllegalArgumentException.class, cursor::read);
        }
        assertThrows(IllegalStateException.class, cursor::read);
    }
}
