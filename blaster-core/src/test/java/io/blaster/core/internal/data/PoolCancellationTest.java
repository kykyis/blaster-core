package io.blaster.core.internal.data;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.data.DataRow;
import io.blaster.spi.data.DataCursor;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PoolCancellationTest {
    @Test
    void repeatedStopPreservesCancellationFailureAheadOfCloseFailure() throws Exception {
        var cancellations = new AtomicInteger();
        var closes = new AtomicInteger();
        var cancelFailure = new IllegalStateException("Cancellation failed");
        var closeFailure = new IllegalArgumentException("Close failed");
        var tracking = new PoolCancellation();
        var cursor = tracking.track(new DataCursor() {
            @Override
            public Optional<DataRow> read() {
                return fail("No reads expected");
            }

            @Override
            public void requestCancel() {
                cancellations.incrementAndGet();
                throw cancelFailure;
            }

            @Override
            public void close() {
                closes.incrementAndGet();
                throw closeFailure;
            }
        });

        tracking.stop();
        tracking.stop();
        var failure = assertThrows(IllegalStateException.class, cursor::close);
        cursor.close();

        assertSame(cancelFailure, failure);
        assertArrayEquals(new Throwable[]{closeFailure}, failure.getSuppressed());
        assertEquals(1, cancellations.get());
        assertEquals(1, closes.get());
    }
}
