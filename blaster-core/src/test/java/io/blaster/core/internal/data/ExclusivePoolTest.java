package io.blaster.core.internal.data;

import java.util.List;
import java.util.Optional;

import io.blaster.api.data.AcquireResult;
import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.api.data.PoolResult.Reason;
import io.blaster.core.run.plan.PoolOptions;
import io.blaster.core.run.plan.PoolOptions.Strategy;
import io.blaster.core.run.plan.TestPool;
import io.blaster.spi.data.DataSeed;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ExclusivePoolTest {
    private static final DataSchema SCHEMA = new DataSchema(List.of(new DataSchema.Column("id", DataType.LONG)));

    @Test
    void ownersCannotHoldTheSamePositionAndCleanupReturnsOutstandingDeliveries() throws Exception {
        try (var pool = pool(1); var owner = new ExclusivePool.Owner(); var other = new ExclusivePool.Owner()) {
            var first = owner.acquire(pool, Optional::empty).orThrow();
            assertEquals(Reason.EXHAUSTED, reason(other.acquire(pool, Optional::empty)));
            first.close();
            var second = other.acquire(pool, Optional::empty).orThrow();
            assertEquals(first.position(), second.position());
            assertNotEquals(first.generation(), second.generation());
            first.close();
            assertEquals(Reason.EXHAUSTED, reason(owner.acquire(pool, Optional::empty)));
            other.close();
            assertEquals(1L, owner.acquire(pool, Optional::empty).orThrow().row().getLong("id"));
        }
    }

    @Test
    void cancelledAcquireLeavesThePositionAvailable() throws Exception {
        try (var pool = pool(1); var owner = new ExclusivePool.Owner()) {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, () -> owner.acquire(pool, Optional::empty));
            assertEquals(1L, owner.acquire(pool, Optional::empty).orThrow().row().getLong("id"));
        }
    }

    private static Reason reason(AcquireResult result) {
        return assertInstanceOf(AcquireResult.Unavailable.class, result).failure().reason();
    }

    private static ExclusivePool pool(int size) {
        return new ExclusivePool(new TestPool("ids", SCHEMA, () -> fail("No cursor expected"),
                new PoolOptions(Strategy.EXCLUSIVE), new DataSeed(0, "ids", "TEST")),
                size == 0 ? List.of() : List.of(DataRow.of(SCHEMA, 1L)));
    }
}
