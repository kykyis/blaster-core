package io.blaster.core.internal.state;

import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;

import io.blaster.api.state.SharedState;
import io.blaster.api.state.StateScope;
import io.blaster.api.state.StateType;
import io.blaster.spi.state.SharedStorage;
import io.blaster.spi.state.StateAddress;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LocalSharedStorageTest {
    private static final StateType<Long> LONG = StateType.of(Long.class);

    @Test
    void publicStorageContractDistinguishesAbsenceAndTypes() {
        SharedStorage storage = new LocalSharedStorage();
        var address = new StateAddress(UUID.randomUUID(), StateScope.TEST, "test");
        try (var state = storage.open(address)) {
            var variable = state.variable("id", new StateType<>(String.class, true));
            assertFalse(variable.get().present());
            assertEquals(0, variable.get().version());
            assertThrows(IllegalArgumentException.class, () -> state.variable("id", LONG));
            assertThrows(IllegalArgumentException.class, () -> new StateType<>(StringBuilder.class, false));
            state.close();
            assertThrows(IllegalStateException.class, variable::get);
        }
        try (var fresh = storage.open(address)) {
            assertFalse(fresh.variable("id", LONG).get().present());
        }
    }

    @Test
    void casHasOneWinnerAndRejectsAnOldVersionAfterAba() {
        try (var state = namespace()) {
            var variable = state.variable("versioned", new StateType<>(String.class, true));
            assertFalse(variable.get().present());
            var original = variable.put(null);
            assertTrue(original.present());
            assertNull(original.value());
            var outcomes = java.util.stream.IntStream.range(0, 100).parallel()
                    .filter(i -> variable.compareAndSet(original.version(), "B")).count();
            assertEquals(1, outcomes);
            assertEquals("B", variable.get().value());
            variable.put(null);
            assertFalse(variable.compareAndSet(original.version(), "stale"));
            assertNull(variable.get().value());
        }
    }

    @Test
    void counterIsExactAndOverflowPreservesItsValue() {
        try (var state = namespace()) {
            var count = state.counter("count");
            java.util.stream.IntStream.range(0, 4_000).parallel().forEach(i -> count.increment(1));
            assertEquals(4_000, state.counter("count").get());
            count.increment(Long.MAX_VALUE - 4_000);
            assertThrows(ArithmeticException.class, () -> count.increment(1));
            assertEquals(Long.MAX_VALUE, count.get());
        }
    }

    @Test
    void mapHasOneWinnerEvenWhenTheStoredValueIsNull() {
        try (var state = namespace()) {
            var map = state.map("ids", LONG, new StateType<>(String.class, true));
            long winners = java.util.stream.IntStream.range(0, 100).parallel()
                    .filter(i -> !map.putIfAbsent(1L, null).present()).count();
            assertEquals(1, winners);
            assertTrue(map.get(1L).present());
            assertNull(map.get(1L).value());
        }
    }

    @Test
    void conflictingMapDeclarationsPublishOnlyOneType() {
        try (var state = namespace()) {
            var won = java.util.stream.Stream.of(LONG, StateType.of(String.class)).parallel().filter(type -> {
                try {
                    state.map("ids", LONG, type);
                    return true;
                } catch (IllegalArgumentException mismatch) {
                    return false;
                }
            }).count();
            assertEquals(1, won);
        }
    }

    @Test
    void boundedQueuePreservesFifoAndHandsEachItemToOneConsumer() {
        try (var state = namespace()) {
            var queue = state.queue("work", LONG, 2);
            assertEquals(io.blaster.api.state.SharedState.Offer.ACCEPTED, queue.offer(1L));
            assertEquals(io.blaster.api.state.SharedState.Offer.ACCEPTED, queue.offer(2L));
            assertEquals(io.blaster.api.state.SharedState.Offer.FULL, queue.offer(3L));
            assertEquals(1L, queue.poll().value());
            assertSingleConcurrentDelivery(queue);
            assertThrows(IllegalArgumentException.class, () -> state.queue("work", LONG, 3));
        }
    }

    private static void assertSingleConcurrentDelivery(SharedState.Queue<Long> queue) {
        var delivered = java.util.stream.IntStream.range(0, 100).parallel()
                .mapToObj(i -> queue.poll()).filter(value -> value.present()).toList();
        assertEquals(1, delivered.size());
        assertEquals(2L, delivered.getFirst().value());
        assertFalse(queue.poll().present());
    }

    @Test
    void setAddsEachElementOnceAndRemovesItAtomically() {
        try (var state = namespace()) {
            var set = state.set("seen", LONG);
            assertEquals(1, java.util.stream.IntStream.range(0, 100).parallel().filter(i -> set.add(3L)).count());
            assertTrue(set.contains(3L));
            assertTrue(set.remove(3L));
            assertFalse(set.remove(3L));
            assertFalse(set.contains(3L));
        }
    }

    @Test
    void fifoPreservesBothProducersSubmissionOrder() throws Exception {
        try (var state = namespace(); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var queue = state.queue("work", LONG, 200);
            var first = workers.submit(() -> offerRange(queue, 0, 100));
            var second = workers.submit(() -> offerRange(queue, 100, 200));
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
            var delivered = LongStream.range(0, 200).mapToObj(i -> queue.poll().value()).toList();
            assertEquals(LongStream.range(0, 100).boxed().toList(), delivered.stream().filter(id -> id < 100).toList());
            assertEquals(LongStream.range(100, 200).boxed().toList(),
                    delivered.stream().filter(id -> id >= 100).toList());
            assertFalse(queue.poll().present());
        }
    }

    private static void offerRange(io.blaster.api.state.SharedState.Queue<Long> queue, int first, int end) {
        for (long value = first; value < end; value++) {
            assertEquals(io.blaster.api.state.SharedState.Offer.ACCEPTED, queue.offer(value));
        }
    }

    private static SharedStorage.Namespace namespace() {
        return new LocalSharedStorage().open(new StateAddress(UUID.randomUUID(), StateScope.TEST, "test"));
    }
}
