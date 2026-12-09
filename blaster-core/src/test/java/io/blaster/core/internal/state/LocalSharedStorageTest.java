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

    private static SharedStorage.Namespace namespace() {
        return new LocalSharedStorage().open(new StateAddress(UUID.randomUUID(), StateScope.TEST, "test"));
    }
}
