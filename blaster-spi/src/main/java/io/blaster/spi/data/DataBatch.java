package io.blaster.spi.data;

import java.util.List;

import io.blaster.api.data.DataRow;

/** A bounded batch with an explicit end-of-input flag. */
public record DataBatch(List<DataRow> rows, boolean eof) {
    public static final int MAX_ROWS = 1024;

    public DataBatch {
        rows = List.copyOf(rows);
        if (rows.size() > MAX_ROWS || rows.isEmpty() && !eof) {
            throw new IllegalArgumentException("Invalid data batch size or end-of-input flag");
        }
    }

    public static void validateRequest(int maxRows) {
        if (maxRows < 1 || maxRows > MAX_ROWS) {
            throw new IllegalArgumentException("Batch size must be between 1 and " + MAX_ROWS);
        }
    }

    /** Applies the request bound to provider implementations that supply their own batches. */
    public static DataBatch read(DataCursor cursor, int maxRows) throws Exception {
        validateRequest(maxRows);
        var batch = cursor.readBatch(maxRows);
        if (batch.rows().size() > maxRows) {
            throw new IllegalStateException("Data provider exceeded the requested batch size");
        }
        return batch;
    }
}
