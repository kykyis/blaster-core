package io.blaster.core.internal.data;

import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

import io.blaster.api.data.DataPool;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.PoolResult;
import io.blaster.api.data.PoolResult.Reason;
import io.blaster.spi.data.DataCursor;

/** Serializes reads on a pool-owned cursor independently of Runner admission. */
public final class SequentialPool implements DataPool, AutoCloseable {
    private final String name;
    private final DataSchema schema;
    private final DataCursor cursor;
    private final ReentrantLock lock = new ReentrantLock();
    private Reason terminal;
    private boolean delivered;
    private boolean closed;

    public SequentialPool(String name, DataSchema schema, DataCursor cursor) {
        this.name = Objects.requireNonNull(name, "name");
        this.schema = Objects.requireNonNull(schema, "schema");
        this.cursor = Objects.requireNonNull(cursor, "cursor");
    }

    @Override
    public DataSchema schema() {
        return schema;
    }

    @Override
    public PoolResult next() throws InterruptedException {
        lock.lockInterruptibly();
        try {
            if (closed) {
                return new PoolResult.Unavailable(name, Reason.CLOSED);
            }
            if (terminal == null) {
                try {
                    var value = cursor.read();
                    if (value.isEmpty()) {
                        terminal = delivered ? Reason.EXHAUSTED : Reason.EMPTY;
                    } else if (schema.equals(value.get().schema())) {
                        delivered = true;
                        return new PoolResult.Delivered(value.get());
                    } else {
                        terminal = Reason.SOURCE_FAILURE;
                    }
                } catch (InterruptedException interrupted) {
                    throw interrupted;
                } catch (Exception failure) {
                    terminal = Reason.SOURCE_FAILURE;
                }
            }
            return new PoolResult.Unavailable(name, terminal);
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
