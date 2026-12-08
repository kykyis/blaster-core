package io.blaster.spi.data;

import java.util.Optional;

import io.blaster.api.data.DataRow;

/** An opened source. Its owner serializes reads and closes it after the last read exits. */
public interface DataCursor extends AutoCloseable {
    /** Returns the next row or an empty result at EOF. Read failures are thrown separately. */
    Optional<DataRow> read() throws Exception;

    @Override
    void close() throws Exception;
}
