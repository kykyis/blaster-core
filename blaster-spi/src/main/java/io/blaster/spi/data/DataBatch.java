package io.blaster.spi.data;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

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

    /** Estimates cell payload in bytes, excluding Java object and collection overhead. */
    public static long payloadBytes(DataRow row) {
        long size = 0;
        for (var value : row.values()) {
            size += switch (value) {
                case null -> 1;
                case String text -> (long) text.length() * Character.BYTES;
                case Long ignored -> Long.BYTES;
                case BigDecimal decimal -> 4L + (decimal.unscaledValue().bitLength() / 8L + 1);
                case Boolean ignored -> 1;
                case UUID ignored -> 16;
                case Instant ignored -> 12;
                default -> throw new IllegalArgumentException("Unsupported data cell type");
            };
        }
        return size;
    }
}
