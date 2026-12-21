package io.blaster.core.internal.data;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.LongStream;

import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.api.data.PoolException;
import io.blaster.api.data.PoolResult;
import io.blaster.api.data.PoolResult.Reason;
import io.blaster.spi.data.DataCursor;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SequentialPoolTest {
    private final DataSchema schema = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));

    @Test
    void issuesEachPositionOnceToConcurrentConsumersWithIndependentPoolPositions() throws Exception {
        var closes = new AtomicInteger();
        try (var first = new SequentialPool("first", schema, cursor(closes));
                var second = new SequentialPool("second", schema, cursor(closes));
                var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var ready = new CountDownLatch(2);
            var results = new java.util.ArrayList<java.util.concurrent.Future<List<Long>>>();
            for (int i = 0; i < 2; i++) {
                results.add(threads.submit(() -> {
                    ready.countDown();
                    assertTrue(ready.await(5, TimeUnit.SECONDS));
                    return readSortedIds(first);
                }));
            }
            var combined = new java.util.ArrayList<Long>();
            for (var result : results) {
                combined.addAll(result.get(5, TimeUnit.SECONDS));
            }
            assertEquals(LongStream.rangeClosed(1, 200).boxed().toList(), combined.stream().sorted().toList());
            assertEquals(1, second.next().orThrow().getLong("id"));
            assertEquals(new PoolResult.Unavailable("first", Reason.EXHAUSTED), first.next());
        }
        assertEquals(2, closes.get());
    }

    private static List<Long> readSortedIds(SequentialPool pool) throws InterruptedException {
        var ids = new java.util.ArrayList<Long>();
        for (var row = pool.next(); row instanceof PoolResult.Delivered; row = pool.next()) {
            ids.add(row.orThrow().getLong("id"));
        }

        assertEquals(ids.stream().sorted().toList(), ids);
        return ids;
    }

    @Test
    void distinguishesEmptyInputEofAndSourceFailureWithoutReplayingRows() throws Exception {
        var reads = new AtomicInteger();
        var closes = new AtomicInteger();
        var cursor = new DataCursor() {
            public Optional<DataRow> read() throws java.io.IOException {
                if (reads.incrementAndGet() == 1) {
                    return Optional.of(DataRow.of(schema, 42));
                }
                throw new java.io.IOException("Private input value");
            }

            public void close() {
                closes.incrementAndGet();
            }
        };
        try (var pool = new SequentialPool("orders", schema, cursor)) {
            assertEquals(42, pool.next().orThrow().getLong("id"));
            var failure = pool.next();
            assertEquals(new PoolResult.Unavailable("orders", Reason.SOURCE_FAILURE), failure);
            assertEquals(failure, pool.next());
            var error = assertThrows(PoolException.class, failure::orThrow);
            assertEquals("SOURCE_FAILURE in data pool 'orders'", error.getMessage());
            assertNull(error.getCause());
        }
        assertEquals(2, reads.get());
        assertEquals(1, closes.get());
        try (var empty = new SequentialPool("empty", schema, new DataCursor() {
            public Optional<DataRow> read() {
                return Optional.empty();
            }

            public void close() {
            }
        })) {
            assertEquals(new PoolResult.Unavailable("empty", Reason.EMPTY), empty.next());
        }
    }

    private DataCursor cursor(AtomicInteger closes) {
        return new DataCursor() {
            private int index;

            public Optional<DataRow> read() {
                return index == 200 ? Optional.empty() : Optional.of(DataRow.of(schema, ++index));
            }

            public void close() {
                closes.incrementAndGet();
            }
        };
    }
}
