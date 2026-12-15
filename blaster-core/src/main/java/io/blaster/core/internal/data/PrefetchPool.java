package io.blaster.core.internal.data;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;

import io.blaster.api.data.DataPool;
import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.PoolResult;
import io.blaster.api.data.PoolResult.Reason;
import io.blaster.core.internal.lifecycle.RejectedSubmission;
import io.blaster.core.run.plan.PoolOptions.Prefetch;
import io.blaster.core.run.plan.TestPool;
import io.blaster.spi.data.DataBatch;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.SourceReadException;

/** One producer owns cursor reads and publishes into a bounded FIFO. */
public final class PrefetchPool implements DataPool, AutoCloseable {
    private final TestPool pool;
    private final DataCursor cursor;
    private final Prefetch limits;
    private final ArrayDeque<Buffered> buffer = new ArrayDeque<>();
    private final Thread producer;
    private long bufferedBytes;
    private boolean stopped;
    private boolean closed;
    private boolean produced;
    private PoolResult.Unavailable terminal;

    private record Buffered(DataRow row, long bytes) {
    }

    public PrefetchPool(TestPool pool, DataCursor cursor) {
        this.pool = pool;
        this.cursor = cursor;
        limits = pool.options().prefetch();
        producer = Thread.ofVirtual().name("blaster-pool-prefetch").unstarted(this::produce);
    }

    public void start() {
        producer.start();
    }

    @Override
    public DataSchema schema() {
        return pool.schema();
    }

    @Override
    public synchronized PoolResult next() throws InterruptedException {
        while (!stopped && terminal == null && buffer.isEmpty()) {
            wait();
        }
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        if (stopped) {
            return new PoolResult.Unavailable(pool.name(), Reason.CLOSED);
        }
        if (buffer.isEmpty()) {
            return terminal;
        }
        var issued = buffer.removeFirst();
        bufferedBytes -= issued.bytes();
        notifyAll();
        return new PoolResult.Delivered(issued.row());
    }

    private void produce() {
        try {
            boolean boundedBatch = cursor.guaranteesBatchPayload(limits.maxRowBytes());
            int request;
            while ((request = reserveBatch(boundedBatch ? limits.batchSize() : 1)) > 0) {
                var batch = boundedBatch ? DataBatch.read(cursor, request) : readOne();
                if (!publish(batch)) {
                    return;
                }
            }
        } catch (SourceReadException failure) {
            finish(new PoolResult.Unavailable(pool.name(), Reason.SOURCE_FAILURE, Optional.of(failure.diagnostic())));
        } catch (Exception | AssertionError | LinkageError failure) {
            finish(new PoolResult.Unavailable(pool.name(), Reason.SOURCE_FAILURE));
        } finally {
            synchronized (this) {
                if (!stopped && terminal == null) {
                    finish(new PoolResult.Unavailable(pool.name(), Reason.SOURCE_FAILURE));
                }
            }
        }
    }

    private DataBatch readOne() throws Exception {
        var row = cursor.read();
        return row.isPresent() ? new DataBatch(List.of(row.orElseThrow()), false) : new DataBatch(List.of(), true);
    }

    private synchronized int reserveBatch(int maxRows) throws InterruptedException {
        while (!stopped) {
            // Only the producer adds to the buffer. Its reservation stays valid while consumers drain it.
            long rowBudget = limits.maxBufferedRows() - buffer.size();
            long byteBudget = (limits.maxBufferedBytes() - bufferedBytes) / limits.maxRowBytes();
            int request = (int) Math.min(maxRows, Math.min(rowBudget, byteBudget));
            if (request > 0) {
                return request;
            }
            wait();
        }
        return 0;
    }

    private synchronized boolean publish(DataBatch batch) {
        if (stopped) {
            return false;
        }
        for (var row : batch.rows()) {
            long bytes = DataBatch.payloadBytes(row);
            if (!schema().equals(row.schema()) || bytes > limits.maxRowBytes()) {
                finish(new PoolResult.Unavailable(pool.name(), Reason.SOURCE_FAILURE));
                return false;
            }
            buffer.addLast(new Buffered(row, bytes));
            bufferedBytes += bytes;
            produced = true;
        }
        if (batch.eof()) {
            finish(new PoolResult.Unavailable(pool.name(), produced ? Reason.EXHAUSTED : Reason.EMPTY));
            return false;
        }
        notifyAll();
        return true;
    }

    private synchronized void finish(PoolResult.Unavailable reason) {
        if (terminal == null && !stopped) {
            terminal = reason;
            notifyAll();
        }
    }

    public void stopDelivery() {
        synchronized (this) {
            if (stopped) {
                return;
            }
            stopped = true;
            notifyAll();
        }
        try {
            Thread.startVirtualThread(producer::interrupt);
        } catch (RejectedExecutionException rejection) {
            RejectedSubmission.start(producer::interrupt, rejection);
        }
    }

    @Override
    public void close() throws Exception {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
        }
        stopDelivery();
        Throwable signalFailure = null;
        if (producer.isAlive()) {
            try {
                cursor.requestCancel();
            } catch (Exception | Error failure) {
                signalFailure = failure;
            }
        }
        boolean interrupted = false;
        try {
            while (producer.isAlive()) {
                try {
                    producer.join();
                } catch (InterruptedException retry) {
                    interrupted = true;
                }
            }
            synchronized (this) {
                buffer.clear();
                bufferedBytes = 0;
            }
            try {
                cursor.close();
            } catch (Exception | Error failure) {
                if (signalFailure == null) {
                    throw failure;
                }
                if (signalFailure != failure) {
                    signalFailure.addSuppressed(failure);
                }
            }
            if (signalFailure instanceof Error error) {
                throw error;
            }
            if (signalFailure instanceof Exception failure) {
                throw failure;
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
