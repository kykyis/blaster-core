package io.blaster.core.internal.data;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.random.RandomGenerator;
import java.util.stream.IntStream;

import io.blaster.api.data.DataPool;
import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.PoolResult;
import io.blaster.api.data.PoolResult.Reason;
import io.blaster.core.run.plan.PoolOptions.Strategy;
import io.blaster.core.run.plan.TestPool;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataSeed;

/** Run-owned delivery state over a bounded immutable snapshot. */
public final class IndexedPool implements DataPool, AutoCloseable {
    private final String name;
    private final DataSchema schema;
    private final Strategy strategy;
    private final boolean reuse;
    private List<DataRow> rows;
    private int[] shuffled;
    private final RandomGenerator random;
    private int index;
    private boolean closed;
    private boolean repeat;

    public static IndexedPool load(TestPool pool, DataSeed seed, DataCursor cursor) throws Exception {
        var options = pool.options();
        return new IndexedPool(pool,
                RowSnapshot.load(pool.name(), cursor, pool.schema(), options.maxRows(), options.maxBytes()), seed);
    }

    IndexedPool(TestPool pool, List<DataRow> rows) {
        this(pool, rows, pool.seed());
    }

    private IndexedPool(TestPool pool, List<DataRow> rows, DataSeed seed) {
        name = pool.name();
        schema = pool.schema();
        strategy = pool.options().strategy();
        reuse = pool.options().reuse();
        this.rows = rows;

        var key = pool.options().uniqueKey();
        if (key != null) {
            validateKeys(rows, key);
        }

        random = seed.generator(strategy.name(), pool.options().seed());
        shuffled = strategy == Strategy.SHUFFLE
                ? shuffle(rows.size(), random)
                : null;
    }

    @Override
    public DataSchema schema() {
        return schema;
    }

    @Override
    public synchronized PoolResult next() {
        if (closed) {
            return new PoolResult.Unavailable(name, Reason.CLOSED);
        }
        if (rows.isEmpty()) {
            return new PoolResult.Unavailable(name, Reason.EMPTY);
        }
        if (strategy == Strategy.CYCLIC) {
            var row = rows.get(index);
            index = (index + 1) % rows.size();
            return new PoolResult.Delivered(row);
        }
        if (strategy == Strategy.RANDOM) {
            return new PoolResult.Delivered(rows.get(random.nextInt(rows.size())));
        }
        if (index == rows.size() && reuse) {
            index = 0;
            repeat = true;
        }
        return index == rows.size()
                ? new PoolResult.Unavailable(name, Reason.EXHAUSTED)
                : new PoolResult.Delivered(rows.get(shuffled == null ? index++ : shuffled[index++]), repeat);
    }

    private static void validateKeys(List<DataRow> rows, String key) {
        var keys = new HashSet<>();
        for (int i = 0; i < rows.size(); i++) {
            var value = rows.get(i).get(key);
            var normalized = value instanceof BigDecimal decimal ? decimal.stripTrailingZeros() : value;
            if (normalized == null || !keys.add(normalized)) {
                throw new IllegalArgumentException(
                        "Null or duplicate unique key in column " + key + " at record " + (i + 1));
            }
        }
    }

    private static int[] shuffle(int size, RandomGenerator random) {
        var order = IntStream.range(0, size).toArray();
        for (int i = size - 1; i > 0; i--) {
            int other = random.nextInt(i + 1);
            int saved = order[i];
            order[i] = order[other];
            order[other] = saved;
        }
        return order;
    }

    @Override
    public synchronized void close() {
        closed = true;
        rows = List.of();
        shuffled = null;
    }
}
