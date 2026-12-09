package io.blaster.core.internal.data;

import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.api.data.PoolResult;
import io.blaster.core.run.plan.PoolOptions;
import io.blaster.core.run.plan.PoolOptions.Strategy;
import io.blaster.core.run.plan.TestPool;
import io.blaster.spi.data.DataSeed;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class IndexedPoolTest {
    private static final DataSchema SCHEMA = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));

    @Test
    void randomSamplesWithReplacementAndReplaysTheSameSeed() {
        var first = values(pool(Strategy.RANDOM, 4), 20);
        assertEquals(first, values(pool(Strategy.RANDOM, 4), 20));
        assertTrue(first.stream().distinct().count() < first.size());
        assertEquals(new PoolResult.Unavailable("ids", PoolResult.Reason.EMPTY), pool(Strategy.RANDOM, 0).next());
    }

    @Test
    void shuffleEmitsOneRepeatablePermutation() {
        var shuffled = pool(Strategy.SHUFFLE, 16);
        var order = values(shuffled, 16);
        assertEquals(order, values(pool(Strategy.SHUFFLE, 16), 16));
        assertEquals(LongStream.range(0, 16).boxed().toList(), order.stream().sorted().toList());
        assertEquals(new PoolResult.Unavailable("ids", PoolResult.Reason.EXHAUSTED), shuffled.next());
    }

    @Test
    void cyclicWrapsInOrderAndHandlesEmptySnapshots() {
        assertEquals(List.of(0L, 1L, 2L, 0L, 1L, 2L), values(pool(Strategy.CYCLIC, 3), 6));
        assertEquals(new PoolResult.Unavailable("ids", PoolResult.Reason.EMPTY), pool(Strategy.CYCLIC, 0).next());
    }

    @Test
    void uniquePositionsAreDeliveredAtMostOnceConcurrently() {
        var unique = pool(Strategy.UNIQUE, 128);
        var rows = IntStream.range(0, 256).parallel().mapToObj(i -> unique.next()).toList();
        var ids = rows.stream().filter(PoolResult.Delivered.class::isInstance)
                .map(item -> item.orThrow().getLong("id")).sorted().toList();
        assertEquals(LongStream.range(0, 128).boxed().toList(), ids);
    }

    @Test
    void duplicateKeysAreRejectedWithoutPrintingTheValue() {
        var pool = new TestPool("ids", SCHEMA, () -> fail("No cursor expected"),
                new PoolOptions(Strategy.UNIQUE, 100, 1_000, null, "id"), new DataSeed(0, "ids", "TEST"));
        var failure = assertThrows(IllegalArgumentException.class, () -> new IndexedPool(pool,
                List.of(DataRow.of(SCHEMA, 8374L), DataRow.of(SCHEMA, 8374L))));
        assertTrue(failure.getMessage().contains("id at record 2"));
        assertFalse(failure.getMessage().contains("8374"));
    }

    @Test
    void reuseMarksEveryDeliveryAfterTheFirstPass() {
        var options = new PoolOptions(Strategy.SEQUENTIAL, 10, 100, null, null, true);
        var pool = new IndexedPool(new TestPool("ids", SCHEMA, () -> fail("No cursor expected"), options,
                new DataSeed(0, "ids", "TEST")), List.of(DataRow.of(SCHEMA, 0L), DataRow.of(SCHEMA, 1L)));
        for (int i = 0; i < 6; i++) {
            var issued = assertInstanceOf(PoolResult.Delivered.class, pool.next());
            assertEquals(i % 2, issued.row().getLong("id"));
            assertEquals(i >= 2, issued.repeat());
        }
        for (var strategy : List.of(Strategy.CYCLIC, Strategy.UNIQUE)) {
            assertThrows(IllegalArgumentException.class, () -> new PoolOptions(strategy, 10, 100, null, null, true));
        }
    }

    private static List<Long> values(IndexedPool pool, int count) {
        return IntStream.range(0, count).mapToObj(index -> pool.next().orThrow().getLong("id")).toList();
    }

    private static IndexedPool pool(Strategy strategy, int size) {
        return new IndexedPool(new TestPool("ids", SCHEMA, () -> fail("No cursor expected"),
                new PoolOptions(strategy), new DataSeed(19, "ids", "TEST")),
                LongStream.range(0, size).mapToObj(id -> DataRow.of(SCHEMA, id)).toList());
    }
}
