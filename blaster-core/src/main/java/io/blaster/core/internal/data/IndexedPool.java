package io.blaster.core.internal.data;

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

/** Run-owned delivery state over a bounded immutable snapshot. */
public final class IndexedPool implements DataPool, AutoCloseable {
    private final TestPool pool;
    private final List<DataRow> rows;
    private final int[] shuffled;
    private final RandomGenerator random;
    private int index;
    private boolean closed;

    public static IndexedPool load(TestPool pool, DataCursor cursor) throws Exception {
        var options = pool.options();
        return new IndexedPool(pool, RowSnapshot.load(cursor, pool.schema(), options.maxRows(), options.maxBytes()));
    }

    IndexedPool(TestPool pool, List<DataRow> rows) {
        this.pool = pool;
        this.rows = rows;
        random = pool.seed().generator(pool.options().strategy().name(), pool.options().seed());
        shuffled = pool.options().strategy() == Strategy.SHUFFLE
                ? shuffle(rows.size(), random) : null;
    }

    @Override public DataSchema schema() { return pool.schema(); }

    @Override
    public synchronized PoolResult next() {
        if (closed) {
            return new PoolResult.Unavailable(pool.name(), Reason.CLOSED);
        }
        if (rows.isEmpty()) {
            return new PoolResult.Unavailable(pool.name(), Reason.EMPTY);
        }
        if (pool.options().strategy() == Strategy.CYCLIC) {
            var row = rows.get(index);
            index = (index + 1) % rows.size();
            return new PoolResult.Delivered(row);
        }
        if (shuffled == null) {
            return new PoolResult.Delivered(rows.get(random.nextInt(rows.size())));
        }
        return index == rows.size() ? new PoolResult.Unavailable(pool.name(), Reason.EXHAUSTED)
                : new PoolResult.Delivered(rows.get(shuffled[index++]));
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

    @Override public synchronized void close() { closed = true; }
}
