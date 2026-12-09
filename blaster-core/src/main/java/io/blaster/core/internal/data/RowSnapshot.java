package io.blaster.core.internal.data;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.spi.data.DataBatch;
import io.blaster.spi.data.DataCursor;

/** Bounded, immutable rows for an indexed pool. Takes ownership of the source cursor. */
final class RowSnapshot {
    private RowSnapshot() {}

    static List<DataRow> load(DataCursor cursor, DataSchema schema, int maxRows, long maxBytes) throws Exception {
        try (cursor) {
            if (maxRows < 1 || maxBytes < 1) {
                throw new IllegalArgumentException("Snapshot limits must be positive");
            }
            var rows = new ArrayList<DataRow>();
            long remaining = maxBytes;
            while (true) {
                int request = (int) Math.min(256, (long) maxRows - rows.size() + 1);
                var batch = DataBatch.read(cursor, request);
                for (var row : batch.rows()) {
                    if (rows.size() >= maxRows) {
                        throw new IllegalStateException("Snapshot row limit exceeded");
                    }
                    if (!schema.equals(row.schema())) {
                        throw new IllegalArgumentException("Snapshot row schema differs from its source");
                    }
                    long bytes = bytes(row);
                    if (bytes > remaining) {
                        throw new IllegalStateException("Snapshot payload limit exceeded");
                    }
                    remaining -= bytes;
                    rows.add(row);
                }
                if (batch.eof()) {
                    return List.copyOf(rows);
                }
            }
        }
    }

    /** Estimates cell payload in bytes, excluding Java object and collection overhead. */
    static long bytes(DataRow row) {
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
                default -> throw new IllegalArgumentException("Unsupported snapshot cell type");
            };
        }
        return size;
    }
}
