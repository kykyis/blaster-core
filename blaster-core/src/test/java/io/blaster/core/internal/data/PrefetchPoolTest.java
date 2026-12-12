package io.blaster.core.internal.data;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.api.data.PoolResult;
import io.blaster.core.run.plan.PoolOptions;
import io.blaster.core.run.plan.PoolOptions.Strategy;
import io.blaster.core.run.plan.TestPool;
import io.blaster.spi.data.DataBatch;
import io.blaster.spi.data.DataCursor;
import io.blaster.spi.data.DataSeed;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PrefetchPoolTest {
    private static final DataSchema SCHEMA = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));

    @Test
    void boundsReservationsAndDrainsBufferedRowsBeforeReadFailure() throws Exception {
        var calls = new AtomicInteger();
        var closes = new AtomicInteger();
        var second = new CountDownLatch(1);
        var cursor = new DataCursor() {
            @Override
            public Optional<DataRow> read() {
                return fail("Expected batch read");
            }

            @Override
            public boolean guaranteesBatchPayload(long maxRowBytes) {
                return maxRowBytes == 8;
            }

            @Override
            public void close() {
                closes.incrementAndGet();
            }

            @Override
            public DataBatch readBatch(int maxRows) throws IOException {
                return switch (calls.incrementAndGet()) {
                    case 1 -> {
                        assertEquals(2, maxRows);
                        yield new DataBatch(List.of(DataRow.of(SCHEMA, 1L)), false);
                    }
                    case 2 -> {
                        assertEquals(1, maxRows);
                        second.countDown();
                        yield new DataBatch(List.of(DataRow.of(SCHEMA, 2L)), false);
                    }
                    default -> throw new IOException("sensitive source failure");
                };
            }
        };
        var options = new PoolOptions(Strategy.SEQUENTIAL, 10, 100, null, null, false, null, null,
                new PoolOptions.Prefetch(10, 4, 16, 8));
        var plan = new TestPool("ids", SCHEMA, () -> cursor, options, new DataSeed(0, "ids", "TEST"));
        try (var pool = new PrefetchPool(plan, cursor)) {
            pool.start();
            assertTrue(second.await(5, TimeUnit.SECONDS));
            assertEquals(2, calls.get());
            assertEquals(1L, pool.next().orThrow().getLong("id"));
            assertEquals(2L, pool.next().orThrow().getLong("id"));
            assertEquals(new PoolResult.Unavailable("ids", PoolResult.Reason.SOURCE_FAILURE), pool.next());
        }
        assertEquals(1, closes.get());
    }

    @Test
    void rejectsFirstOversizedRowBeforeReadingAnotherEvenWithBufferedRows() throws Exception {
        var schema = new DataSchema(List.of(new DataSchema.Column("text", DataType.STRING)));
        for (int validPrefix : List.of(0, 1)) {
            var reads = new AtomicInteger();
            var oversized = new CountDownLatch(1);
            var options = new PoolOptions(Strategy.SEQUENTIAL, 10, 100, null, null, false, null, null,
                    new PoolOptions.Prefetch(3, 3, 24, 8));
            var cursor = new DataCursor() {
                @Override
                public Optional<DataRow> read() {
                    int read = reads.getAndIncrement();
                    if (read > validPrefix) {
                        return fail("Read past the first oversized record");
                    }
                    if (read == validPrefix) {
                        oversized.countDown();
                    }
                    return Optional.of(DataRow.of(schema, read < validPrefix ? "fits" : "0123456789"));
                }

                @Override
                public DataBatch readBatch(int maxRows) {
                    return fail("Unchecked batches must not run");
                }

                @Override
                public void close() {
                }
            };
            var binding = new TestPool("text", schema, () -> cursor, options, new DataSeed(0, "text", "TEST"));
            try (var pool = new PrefetchPool(binding, cursor)) {
                pool.start();
                assertTrue(oversized.await(5, TimeUnit.SECONDS));
                if (validPrefix == 1) {
                    assertEquals("fits", pool.next().orThrow().get("text"));
                }
                assertEquals(new PoolResult.Unavailable("text", PoolResult.Reason.SOURCE_FAILURE), pool.next());
                assertEquals(validPrefix + 1, reads.get());
            }
        }
    }
}
