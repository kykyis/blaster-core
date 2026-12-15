package io.blaster.core.internal.data;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import io.blaster.api.data.DataRow;
import io.blaster.core.internal.lifecycle.RejectedSubmission;
import io.blaster.spi.data.DataBatch;
import io.blaster.spi.data.DataCursor;

/** Tracks read cancellation independently of admission and waits for it before closing a cursor. */
public final class PoolCancellation {
    private final Set<Cursor> cursors = new HashSet<>();
    private boolean stopped;

    public Cursor track(DataCursor source) {
        var cursor = new Cursor(source);
        boolean cancel;
        synchronized (this) {
            cursors.add(cursor);
            cancel = stopped;
        }
        if (cancel) {
            cursor.requestCancel();
        }
        return cursor;
    }

    public void stop() {
        ArrayList<Cursor> pending;
        synchronized (this) {
            if (stopped) {
                return;
            }
            stopped = true;
            pending = new ArrayList<>(cursors);
        }
        pending.forEach(Cursor::requestCancel);
    }

    private synchronized void forget(Cursor cursor) {
        cursors.remove(cursor);
    }

    public final class Cursor implements DataCursor {
        private final DataCursor source;
        private Runnable onCancel;
        private CompletableFuture<Throwable> cancellation;
        private boolean closing;

        private Cursor(DataCursor source) {
            this.source = source;
        }

        public synchronized void onCancel(Runnable action) {
            if (cancellation == null) {
                onCancel = action;
            } else {
                action.run();
            }
        }

        @Override
        public synchronized void requestCancel() {
            if (closing || cancellation != null) {
                return;
            }
            if (onCancel != null) {
                onCancel.run();
                onCancel = null;
            }
            cancellation = CompletableFuture.supplyAsync(() -> {
                try {
                    source.requestCancel();
                    return null;
                } catch (Exception | Error failure) {
                    return failure;
                }
            }, RejectedSubmission.withFallback(Thread::startVirtualThread));
        }

        @Override
        public Optional<DataRow> read() throws Exception {
            checkCancelled();
            var value = source.read();
            checkCancelled();
            return value;
        }

        @Override
        public DataBatch readBatch(int maxRows) throws Exception {
            checkCancelled();
            var batch = source.readBatch(maxRows);
            checkCancelled();
            return batch;
        }

        @Override
        public boolean guaranteesBatchPayload(long maxRowBytes) {
            return source.guaranteesBatchPayload(maxRowBytes);
        }

        private synchronized void checkCancelled() throws InterruptedException {
            if (cancellation != null || Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("Pool reading cancelled");
            }
        }

        @Override
        public void close() throws Exception {
            CompletableFuture<Throwable> pending;
            synchronized (this) {
                if (closing) {
                    return;
                }
                closing = true;
                pending = cancellation;
                onCancel = null;
            }
            forget(this);
            var prior = pending == null ? null : pending.join();
            try {
                source.close();
            } catch (Exception | Error failure) {
                if (prior == null) {
                    throw failure;
                }
                if (prior != failure) {
                    prior.addSuppressed(failure);
                }
            }
            if (prior instanceof Error error) {
                throw error;
            }
            if (prior instanceof Exception failure) {
                throw failure;
            }
        }
    }
}
