package io.blaster.spi.data;

import java.util.ArrayList;
import java.util.Optional;

import io.blaster.api.data.DataRow;

/** An opened source. Its owner serializes reads and closes it after the last read exits. */
public interface DataCursor extends AutoCloseable {
    /** Returns the next row or an empty result at EOF. Read failures are thrown separately. */
    Optional<DataRow> read() throws Exception;

    /** Returns up to maxRows rows. A short batch can still have more rows available. */
    default DataBatch readBatch(int maxRows) throws Exception {
        DataBatch.validateRequest(maxRows);
        var rows = new ArrayList<DataRow>(maxRows);
        while (rows.size() < maxRows) {
            var next = read();
            if (next.isEmpty()) {
                return new DataBatch(rows, true);
            }
            rows.add(next.orElseThrow());
        }
        return new DataBatch(rows, false);
    }

    /**
     * Opts into prefetch batching when every row built or retained in a batch can be bounded by
     * the requested ceiling. Payload is measured by {@link DataBatch#payloadBytes(DataRow)}.
     * Implementations must reject an over-limit record before accumulating more rows.
     * Cursors without this guarantee are read one row at a time by prefetch.
     */
    default boolean guaranteesBatchPayload(long maxRowBytes) {
        return false;
    }

    /** Signals a pending read from another thread. This does not close the cursor. */
    default void requestCancel() throws Exception {
    }

    @Override
    void close() throws Exception;
}
