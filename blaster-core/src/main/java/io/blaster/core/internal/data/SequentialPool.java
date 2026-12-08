package io.blaster.core.internal.data;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

import io.blaster.api.data.DataRow;
import io.blaster.spi.data.DataCursor;

/** Serializes reads on a pool-owned cursor independently of Runner admission. */
public final class SequentialPool implements AutoCloseable {
    private final DataCursor cursor;
    private final ReentrantLock lock = new ReentrantLock();
    private boolean exhausted;
    private boolean closed;

    public SequentialPool(DataCursor cursor) {
        this.cursor = Objects.requireNonNull(cursor, "cursor");
    }

    public Optional<DataRow> next() throws Exception {
        lock.lockInterruptibly();
        try {
            if (closed) {
                throw new IllegalStateException("Data pool is closed");
            }
            if (exhausted) {
                return Optional.empty();
            }
            var row = cursor.read();
            exhausted = row.isEmpty();
            return row;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void close() throws Exception {
        lock.lock();
        try {
            if (!closed) {
                closed = true;
                cursor.close();
            }
        } finally {
            lock.unlock();
        }
    }
}
