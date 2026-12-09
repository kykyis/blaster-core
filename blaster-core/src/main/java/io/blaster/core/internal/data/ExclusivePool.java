package io.blaster.core.internal.data;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import io.blaster.api.data.AcquireResult;
import io.blaster.api.data.DataLease;
import io.blaster.api.data.DataPool;
import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.PoolResult;
import io.blaster.api.data.PoolResult.Reason;
import io.blaster.core.run.plan.TestPool;
import io.blaster.spi.data.DataCursor;

/** Linearizes reservations and releases for one immutable snapshot. */
public final class ExclusivePool implements DataPool, AutoCloseable {
    private final TestPool pool;
    private final List<DataRow> rows;
    private final ArrayDeque<Integer> free = new ArrayDeque<>();
    private final Handle[] active;
    private final long[] generations;
    private boolean closed;

    public static ExclusivePool load(TestPool pool, DataCursor cursor) throws Exception {
        var options = pool.options();
        return new ExclusivePool(pool, RowSnapshot.load(cursor, pool.schema(), options.maxRows(), options.maxBytes()));
    }

    ExclusivePool(TestPool pool, List<DataRow> rows) {
        this.pool = pool;
        this.rows = rows;
        active = new Handle[rows.size()];
        generations = new long[rows.size()];
        for (int i = 0; i < rows.size(); i++) {
            free.addLast(i);
        }
    }

    /** One cleanup registration per VU, even when it acquires many rows. */
    public static final class Owner implements AutoCloseable {
        private final Set<ExclusivePool> pools = new HashSet<>();

        public AcquireResult acquire(DataPool pool, Supplier<Optional<Duration>> budget) throws InterruptedException {
            if (!(pool instanceof ExclusivePool exclusive)) {
                throw new IllegalArgumentException("The selected pool does not support exclusive acquisition");
            }
            pools.add(exclusive);
            return exclusive.acquire(this, budget);
        }

        @Override
        public void close() {
            pools.forEach(pool -> pool.releaseAll(this));
            pools.clear();
        }
    }

    @Override public DataSchema schema() { return pool.schema(); }

    @Override
    public PoolResult next() {
        throw new IllegalStateException("Use UserContext.acquire for an exclusive pool");
    }

    private synchronized AcquireResult acquire(Owner owner, Supplier<Optional<Duration>> budget)
            throws InterruptedException {
        checkInterrupted();
        if (closed) {
            return unavailable(Reason.CLOSED);
        }
        if (rows.isEmpty()) {
            return unavailable(Reason.EMPTY);
        }
        if (free.isEmpty()) {
            return unavailable(Reason.EXHAUSTED);
        }
        return reserve(owner);
    }

    private AcquireResult reserve(Owner owner) throws InterruptedException {
        checkInterrupted();
        int position = free.getFirst();
        long generation = Math.incrementExact(generations[position]);
        var handle = new Handle(owner, position, generation);
        free.removeFirst();
        generations[position] = generation;
        active[position] = handle;
        if (Thread.interrupted()) {
            release(handle);
            throw new InterruptedException();
        }
        return new AcquireResult.Acquired(handle);
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
    }

    private AcquireResult unavailable(Reason reason) {
        return new AcquireResult.Unavailable(new PoolResult.Unavailable(pool.name(), reason));
    }

    private synchronized void release(Handle handle) {
        int position = handle.position();
        if (active[position] == handle) {
            active[position] = null;
            free.addLast(position);
        }
    }

    private synchronized void releaseAll(Owner owner) {
        for (var handle : active) {
            if (handle != null && handle.owner == owner) {
                release(handle);
            }
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        java.util.Arrays.fill(active, null);
        free.clear();
    }

    private final class Handle implements DataLease {
        private final Owner owner;
        private final int position;
        private final long generation;

        private Handle(Owner owner, int position, long generation) {
            this.owner = owner;
            this.position = position;
            this.generation = generation;
        }

        @Override public DataRow row() { return rows.get(position); }
        @Override public int position() { return position; }
        @Override public long generation() { return generation; }
        @Override public void close() { release(this); }
    }
}
