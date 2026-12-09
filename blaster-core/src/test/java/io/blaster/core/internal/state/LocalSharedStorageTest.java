package io.blaster.core.internal.state;

import java.util.UUID;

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

    private static SharedStorage.Namespace namespace() {
        return new LocalSharedStorage().open(new StateAddress(UUID.randomUUID(), StateScope.TEST, "test"));
    }
}
