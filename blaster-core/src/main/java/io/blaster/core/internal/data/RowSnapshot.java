package io.blaster.core.internal.data;

import java.util.ArrayList;
import java.util.List;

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
                var batch = DataBatch.read(cursor, 1);
                for (var row : batch.rows()) {
                    if (rows.size() >= maxRows) {
                        throw new IllegalStateException("Snapshot row limit exceeded");
                    }
                    if (!schema.equals(row.schema())) {
                        throw new IllegalArgumentException("Snapshot row schema differs from its source");
                    }
                    long bytes = DataBatch.payloadBytes(row);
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
}
