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
import io.blaster.spi.data.DataCursor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SequentialPoolTest {
    private final DataSchema schema = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));

    @Test
    void issuesEachPositionOnceToConcurrentConsumersWithIndependentPoolPositions() throws Exception {
        var closes = new AtomicInteger();
        try (var first = new SequentialPool(cursor(closes)); var second = new SequentialPool(cursor(closes));
             var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var ready = new CountDownLatch(2);
            var results = new java.util.ArrayList<java.util.concurrent.Future<List<Long>>>();
            for (int i = 0; i < 2; i++) {
                results.add(threads.submit(() -> {
                    ready.countDown();
                    assertTrue(ready.await(5, TimeUnit.SECONDS));
                    var ids = new java.util.ArrayList<Long>();
                    for (var row = first.next(); row.isPresent(); row = first.next()) {
                        ids.add(row.orElseThrow().getLong("id"));
                    }
                    assertEquals(ids.stream().sorted().toList(), ids);
                    return ids;
                }));
            }
            var combined = new java.util.ArrayList<Long>();
            for (var result : results) {
                combined.addAll(result.get(5, TimeUnit.SECONDS));
            }
            assertEquals(LongStream.rangeClosed(1, 200).boxed().toList(), combined.stream().sorted().toList());
            assertEquals(1, second.next().orElseThrow().getLong("id"));
            assertTrue(first.next().isEmpty());
        }
        assertEquals(2, closes.get());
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
