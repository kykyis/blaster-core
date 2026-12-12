package io.blaster.core.internal.data;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import io.blaster.api.data.AcquireResult;
import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.DataType;
import io.blaster.api.data.PoolResult.Reason;
import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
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
            assertFalse(second.active());
            assertEquals(Reason.CLOSED, reason(other.acquire(pool, Optional::empty)));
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

    @Test
    void waitUsesFifoCapacityAndAnExactMonotonicDeadline() throws Exception {
        var now = new AtomicLong();
        var callbacks = new LinkedBlockingQueue<Runnable>();
        DeadlineTimer timer = new DeadlineTimer() {
            public Ticket schedule(long deadline, Runnable callback) {
                callbacks.add(callback);
                return () -> true;
            }

            public void close() {
            }
        };
        var options = new PoolOptions(Strategy.EXCLUSIVE, 10, 100, null, null, false,
                new PoolOptions.Wait(2, Duration.ofNanos(10)));
        try (var pool = pool(1, options, new NanoClock(now::get), timer);
                var initial = new ExclusivePool.Owner();
                var oldest = new ExclusivePool.Owner();
                var newest = new ExclusivePool.Owner()) {
            var active = initial.acquire(pool, Optional::empty).orThrow();
            var first = acquireOnThread(oldest, pool);
            assertNotNull(callbacks.poll(5, TimeUnit.SECONDS));
            var second = acquireOnThread(newest, pool);
            var timeout = callbacks.poll(5, TimeUnit.SECONDS);
            assertNotNull(timeout);
            assertEquals(Reason.QUEUE_FULL, reason(initial.acquire(pool, Optional::empty)));
            active.close();
            try (var lease = first.get(5, TimeUnit.SECONDS).orThrow()) {
                now.set(10);
                timeout.run();
                assertEquals(Reason.WAIT_TIMEOUT, reason(second.get(5, TimeUnit.SECONDS)));
            }
        }
        try (var empty = pool(0, options, new NanoClock(now::get), timer); var owner = new ExclusivePool.Owner()) {
            assertEquals(Reason.EMPTY, reason(owner.acquire(empty, Optional::empty)));
        }
    }

    @Test
    void expiredLeaseCanBeAcquiredAgainAndStaleReleaseCannotAffectIt() throws Exception {
        var now = new AtomicLong(100);
        var callbacks = new LinkedBlockingQueue<Runnable>();
        DeadlineTimer timer = new DeadlineTimer() {
            public Ticket schedule(long deadline, Runnable callback) {
                callbacks.add(callback);
                return () -> true;
            }

            public void close() {
            }
        };
        var options = new PoolOptions(Strategy.EXCLUSIVE, 10, 100, null, null, false, null, Duration.ofNanos(8));
        try (var pool = pool(1, options, new NanoClock(now::get), timer);
                var first = new ExclusivePool.Owner();
                var next = new ExclusivePool.Owner()) {
            var old = first.acquire(pool, Optional::empty).orThrow();
            var delayed = callbacks.poll(5, TimeUnit.SECONDS);
            assertNotNull(delayed);
            now.set(107);
            assertTrue(old.active());
            assertEquals(Reason.EXHAUSTED, reason(next.acquire(pool, Optional::empty)));
            now.set(108);
            assertFalse(old.active());
            var current = next.acquire(pool, Optional::empty).orThrow();
            delayed.run();
            old.close();
            assertTrue(current.active());
            assertEquals(old.generation() + 1, current.generation());
            pool.close();
            assertFalse(current.active());
        }
    }

    private static CompletableFuture<AcquireResult> acquireOnThread(ExclusivePool.Owner owner, ExclusivePool pool) {
        var result = new CompletableFuture<AcquireResult>();
        Thread.startVirtualThread(() -> {
            try {
                result.complete(owner.acquire(pool, Optional::empty));
            } catch (Exception failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    @Test
    void cancellationBeforeHandlePublicationRollsBackTheReservation() throws Exception {
        var checks = new AtomicInteger();
        var binding = new TestPool("ids", SCHEMA, () -> fail("No cursor expected"),
                new PoolOptions(Strategy.EXCLUSIVE), new DataSeed(0, "ids", "TEST"));
        try (var pool = new ExclusivePool(binding, List.of(DataRow.of(SCHEMA, 1L)), NanoClock.system(), null,
                () -> checks.incrementAndGet() == 4); var owner = new ExclusivePool.Owner()) {
            assertThrows(InterruptedException.class, () -> owner.acquire(pool, Optional::empty));
            assertEquals(2L, owner.acquire(pool, Optional::empty).orThrow().generation());
        }
    }

    @Test
    void cleanupOfAnOwnerThatReturnedItsRowsDoesNotNeedThePoolLock() throws Exception {
        try (var pool = pool(1); var owner = new ExclusivePool.Owner(); var other = new ExclusivePool.Owner()) {
            owner.acquire(pool, Optional::empty).orThrow().close();
            var active = other.acquire(pool, Optional::empty).orThrow();
            var finished = new CompletableFuture<Void>();
            synchronized (pool) {
                Thread.startVirtualThread(() -> {
                    owner.close();
                    finished.complete(null);
                });
                finished.get(5, TimeUnit.SECONDS);
            }
            assertTrue(active.active());
        }
    }

    @Test
    void closingAnOwnerWakesItsPendingAcquisition() throws Exception {
        var deadlines = new LinkedBlockingQueue<Runnable>();
        DeadlineTimer timer = new DeadlineTimer() {
            public Ticket schedule(long deadline, Runnable callback) {
                deadlines.add(callback);
                return () -> true;
            }

            public void close() {
            }
        };
        var options = new PoolOptions(Strategy.EXCLUSIVE, 10, 100, null, null, false,
                new PoolOptions.Wait(1, Duration.ofSeconds(30)));
        try (var pool = pool(1, options, new NanoClock(() -> 0), timer);
                var holder = new ExclusivePool.Owner();
                var waiter = new ExclusivePool.Owner()) {
            var active = holder.acquire(pool, Optional::empty).orThrow();
            var waiting = acquireOnThread(waiter, pool);
            assertNotNull(deadlines.poll(5, TimeUnit.SECONDS));
            waiter.close();
            assertEquals(Reason.CLOSED, reason(waiting.get(5, TimeUnit.SECONDS)));
            assertTrue(active.active());
        }
    }

    private static Reason reason(AcquireResult result) {
        return assertInstanceOf(AcquireResult.Unavailable.class, result).failure().reason();
    }

    private static ExclusivePool pool(int size) {
        return pool(size, new PoolOptions(Strategy.EXCLUSIVE), NanoClock.system(), null);
    }

    private static ExclusivePool pool(int size, PoolOptions options, NanoClock clock, DeadlineTimer timer) {
        return new ExclusivePool(new TestPool("ids", SCHEMA, () -> fail("No cursor expected"),
                options, new DataSeed(0, "ids", "TEST")),
                size == 0 ? List.of() : List.of(DataRow.of(SCHEMA, 1L)), clock, timer, () -> false);
    }
}
