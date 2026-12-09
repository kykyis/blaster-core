package io.blaster.core.internal.data;

import java.util.List;
import java.util.random.RandomGenerator;

import io.blaster.api.data.DataPool;
import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.PoolResult;
import io.blaster.api.data.PoolResult.Reason;
import io.blaster.core.run.plan.TestPool;
import io.blaster.spi.data.DataCursor;

/** Run-owned delivery state over a bounded immutable snapshot. */
public final class IndexedPool implements DataPool, AutoCloseable {
    private final TestPool pool;
    private final List<DataRow> rows;
    private final RandomGenerator random;
    private boolean closed;

    public static IndexedPool load(TestPool pool, DataCursor cursor) throws Exception {
        var options = pool.options();
        return new IndexedPool(pool, RowSnapshot.load(cursor, pool.schema(), options.maxRows(), options.maxBytes()));
    }

    IndexedPool(TestPool pool, List<DataRow> rows) {
        this.pool = pool;
        this.rows = rows;
        random = pool.seed().generator("strategy", pool.options().seed());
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
        return new PoolResult.Delivered(rows.get(random.nextInt(rows.size())));
    }

    @Override public synchronized void close() { closed = true; }
}
