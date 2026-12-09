package io.blaster.core.internal.data;

import java.util.List;
import java.util.stream.LongStream;
import java.util.stream.IntStream;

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

    private static List<Long> values(IndexedPool pool, int count) {
        return IntStream.range(0, count).mapToObj(index -> pool.next().orThrow().getLong("id")).toList();
    }

    private static IndexedPool pool(Strategy strategy, int size) {
        return new IndexedPool(new TestPool("ids", SCHEMA, () -> fail("No cursor expected"),
                new PoolOptions(strategy), new DataSeed(19, "ids", "TEST")),
                LongStream.range(0, size).mapToObj(id -> DataRow.of(SCHEMA, id)).toList());
    }
}
