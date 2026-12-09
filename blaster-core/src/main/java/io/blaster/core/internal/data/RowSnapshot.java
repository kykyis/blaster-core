package io.blaster.core.internal.data;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.SourceDiagnostic;
import io.blaster.spi.data.DataBatch;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.SourceReadException;

/** Bounded, immutable rows for an indexed pool. Takes ownership of the source cursor. */
final class RowSnapshot {
    private RowSnapshot() {
    }

    static List<DataRow> load(String name, DataCursor cursor, DataSchema schema, int maxRows, long maxBytes)
            throws Exception {
        try (AutoCloseable owned = () -> sourceOperation(name, "Could not close the data source", () -> {
            cursor.close();
            return null;
        })) {
            if (maxRows < 1 || maxBytes < 1) {
                throw new IllegalArgumentException("Snapshot limits must be positive");
            }
            var rows = new ArrayList<DataRow>();
            long remaining = maxBytes;
            while (true) {
                var batch = sourceOperation(name, "Could not read the data source", () -> DataBatch.read(cursor, 1));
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

    private static <T> T sourceOperation(String name, String detail, Callable<T> operation) throws Exception {
        try {
            return operation.call();
        } catch (SourceReadException failure) {
            // The diagnostic is an explicit SPI contract. The original throwable can contain other data.
            throw new SourceReadException(failure.diagnostic());
        } catch (InterruptedException stopped) {
            throw new InterruptedException("Snapshot source operation interrupted");
        } catch (Exception failure) {
            throw new SourceReadException(new SourceDiagnostic(name, null, null, null, detail));
        } catch (AssertionError failure) {
            throw new AssertionError(detail);
        } catch (Error failure) {
            throw new Error(detail);
        }
    }
}
