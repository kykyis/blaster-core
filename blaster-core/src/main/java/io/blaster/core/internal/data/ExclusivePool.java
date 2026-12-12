package io.blaster.core.internal.data;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import io.blaster.api.data.AcquireResult;
import io.blaster.api.data.DataLease;
import io.blaster.api.data.DataPool;
import io.blaster.api.data.DataRow;
import io.blaster.api.data.DataSchema;
import io.blaster.api.data.PoolResult;
import io.blaster.api.data.PoolResult.Reason;
import io.blaster.core.internal.time.DeadlineTimer;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.plan.PoolOptions;
import io.blaster.core.run.plan.TestPool;
import io.blaster.spi.data.DataCursor;

/** Linearizes reservations and releases for one immutable snapshot. */
public final class ExclusivePool implements DataPool, AutoCloseable {
    private final String name;
    private final DataSchema schema;
    private final PoolOptions options;
    private List<DataRow> rows;
    private final ArrayDeque<Integer> free = new ArrayDeque<>();
    private final Handle[] active;
    private final long[] generations;
    private final BooleanSupplier cancelling;
    private final NanoClock clock;
    private final DeadlineTimer timer;
    private final PriorityQueue<Handle> leases = new PriorityQueue<>(
            (left, right) -> Long.compare(NanoClock.elapsed(right.deadline, left.deadline), 0));
    private DeadlineTimer.Ticket leaseWake;
    private final ArrayDeque<Waiter> waiters = new ArrayDeque<>();
    private boolean closed;

    private static final class Waiter {
        private final long deadline;

        private Waiter(long deadline) {
            this.deadline = deadline;
        }
    }

    public static ExclusivePool load(TestPool pool, DataCursor cursor, NanoClock clock, DeadlineTimer timer,
            BooleanSupplier cancelling) throws Exception {
        var options = pool.options();
        return new ExclusivePool(pool,
                RowSnapshot.load(pool.name(), cursor, pool.schema(), options.maxRows(), options.maxBytes()),
                clock, timer, cancelling);
    }

    ExclusivePool(TestPool pool, List<DataRow> rows, NanoClock clock, DeadlineTimer timer, BooleanSupplier cancelling) {
        name = pool.name();
        schema = pool.schema();
        options = pool.options();
        this.cancelling = cancelling;
        this.clock = clock;
        this.timer = timer;

        this.rows = rows;
        active = new Handle[rows.size()];
        generations = new long[rows.size()];
        for (int i = 0; i < rows.size(); i++) {
            free.addLast(i);
        }
    }

    /** One cleanup registration per VU, even when it acquires many rows. */
    public static final class Owner implements AutoCloseable {
        private final Set<Handle> active = new HashSet<>();
        private final Map<ExclusivePool, Integer> waiting = new HashMap<>();
        private volatile boolean closed;

        public AcquireResult acquire(DataPool pool, Supplier<Optional<Duration>> budget) throws InterruptedException {
            if (!(pool instanceof ExclusivePool exclusive)) {
                throw new IllegalArgumentException("The selected pool does not support exclusive acquisition");
            }
            return exclusive.acquire(this, budget);
        }

        private synchronized boolean add(Handle handle) {
            return !closed && active.add(handle);
        }

        private synchronized void remove(Handle handle) {
            active.remove(handle);
        }

        private synchronized boolean beginWait(ExclusivePool pool) {
            if (closed) {
                return false;
            }
            waiting.merge(pool, 1, Integer::sum);
            return true;
        }

        private synchronized void endWait(ExclusivePool pool) {
            waiting.computeIfPresent(pool, (key, count) -> count == 1 ? null : count - 1);
        }

        @Override
        public void close() {
            List<Handle> held;
            List<ExclusivePool> pending;
            synchronized (this) {
                closed = true;
                held = List.copyOf(active);
                pending = List.copyOf(waiting.keySet());
                active.clear();
                waiting.clear();
            }
            held.forEach(Handle::close);
            pending.forEach(ExclusivePool::wakeWaiters);
        }
    }

    @Override
    public DataSchema schema() {
        return schema;
    }

    @Override
    public PoolResult next() {
        throw new IllegalStateException("Use UserContext.acquire for an exclusive pool");
    }

    private synchronized AcquireResult acquire(Owner owner, Supplier<Optional<Duration>> budget)
            throws InterruptedException {
        checkInterrupted();
        if (closed || owner.closed) {
            return unavailable(Reason.CLOSED);
        }
        if (rows.isEmpty()) {
            return unavailable(Reason.EMPTY);
        }

        long now = clock.now();
        expireLeases(now);
        var waitPolicy = options.waitPolicy();
        if (waitPolicy == null) {
            return free.isEmpty() ? unavailable(Reason.EXHAUSTED) : reserve(owner, null);
        }

        long waitNanos = waitPolicy.timeout().toNanos();
        var remaining = budget.get();
        if (remaining.isPresent() && remaining.get().compareTo(waitPolicy.timeout()) < 0) {
            waitNanos = remaining.get().toNanos();
        }
        long deadline = now + waitNanos;
        now = clock.now();
        if (expired(deadline, now)) {
            return unavailable(Reason.WAIT_TIMEOUT);
        }

        removeExpiredWaiters(now);
        if (!free.isEmpty() && waiters.isEmpty()) {
            return reserve(owner, deadline);
        }
        if (waiters.size() >= waitPolicy.capacity()) {
            return unavailable(Reason.QUEUE_FULL);
        }
        return awaitRow(owner, deadline);
    }

    private AcquireResult awaitRow(Owner owner, long deadline) throws InterruptedException {
        if (!owner.beginWait(this)) {
            return unavailable(Reason.CLOSED);
        }
        try {
            var waiter = new Waiter(deadline);
            var ticket = timer.schedule(deadline, this::wakeWaiters);
            waiters.addLast(waiter);

            try {
                while (true) {
                    checkInterrupted();
                    if (closed || owner.closed) {
                        return unavailable(Reason.CLOSED);
                    }
                    long now = clock.now();
                    if (expired(deadline, now)) {
                        return unavailable(Reason.WAIT_TIMEOUT);
                    }

                    expireLeases(now);
                    removeExpiredWaiters(now);
                    if (waiters.peekFirst() == waiter && !free.isEmpty()) {
                        return reserve(owner, deadline);
                    }
                    wait();
                }
            } finally {
                ticket.cancel();
                waiters.remove(waiter);
                notifyAll();
            }
        } finally {
            owner.endWait(this);
        }
    }

    private void removeExpiredWaiters(long now) {
        if (waiters.removeIf(waiter -> expired(waiter.deadline, now))) {
            notifyAll();
        }
    }

    private synchronized void wakeWaiters() {
        notifyAll();
    }

    private static boolean expired(long deadline, long now) {
        return NanoClock.elapsed(deadline, now) >= 0;
    }

    private AcquireResult reserve(Owner owner, Long waitDeadline) throws InterruptedException {
        checkInterrupted();
        int position = free.getFirst();
        long generation = Math.incrementExact(generations[position]);
        var duration = options.leaseDuration();
        checkInterrupted();
        if (owner.closed) {
            return unavailable(Reason.CLOSED);
        }

        long now = clock.now();
        if (waitDeadline != null && expired(waitDeadline, now)) {
            return unavailable(Reason.WAIT_TIMEOUT);
        }

        long deadline = duration == null ? 0 : now + duration.toNanos();
        var handle = new Handle(owner, rows.get(position), position, generation, deadline);
        free.removeFirst();
        generations[position] = generation;
        active[position] = handle;

        try {
            checkInterrupted();
            if (owner.closed) {
                release(handle);
                return unavailable(Reason.CLOSED);
            }
            if (waitDeadline != null && expired(waitDeadline, clock.now())) {
                release(handle);
                return unavailable(Reason.WAIT_TIMEOUT);
            }
            if (!owner.add(handle)) {
                release(handle);
                return unavailable(Reason.CLOSED);
            }
            if (duration != null) {
                leases.add(handle);
                if (leases.peek() == handle) {
                    scheduleLeaseWake();
                }
            }
            return new AcquireResult.Acquired(handle);
        } catch (InterruptedException | RuntimeException | Error failure) {
            release(handle);
            throw failure;
        }
    }

    private void checkInterrupted() throws InterruptedException {
        if (Thread.interrupted() || cancelling.getAsBoolean()) {
            throw new InterruptedException();
        }
    }

    private AcquireResult unavailable(Reason reason) {
        return new AcquireResult.Unavailable(new PoolResult.Unavailable(name, reason));
    }

    private synchronized void release(Handle handle) {
        int position = handle.position();
        if (active[position] == handle) {
            boolean first = leases.peek() == handle;
            leases.remove(handle);
            returnPosition(handle);
            if (first) {
                scheduleLeaseWake();
            }
        }
    }

    private void returnPosition(Handle handle) {
        active[handle.position] = null;
        handle.owner.remove(handle);
        free.addLast(handle.position);
        notifyAll();
    }

    private void expireLeases(long now) {
        boolean changed = false;
        while (!leases.isEmpty() && expired(leases.peek().deadline, now)) {
            returnPosition(leases.remove());
            changed = true;
        }
        if (changed) {
            scheduleLeaseWake();
        }
    }

    private void scheduleLeaseWake() {
        if (leaseWake != null) {
            leaseWake.cancel();
        }
        leaseWake = leases.isEmpty() ? null : timer.schedule(leases.peek().deadline, this::onLeaseDeadline);
    }

    private synchronized void onLeaseDeadline() {
        expireLeases(clock.now());
    }

    private synchronized boolean active(Handle handle) {
        return active[handle.position] == handle
                && (options.leaseDuration() == null || !expired(handle.deadline, clock.now()));
    }

    @Override
    public synchronized void close() {
        closed = true;
        rows = List.of();

        for (int i = 0; i < active.length; i++) {
            var handle = active[i];
            if (handle != null) {
                handle.owner.remove(handle);
                active[i] = null;
            }
        }

        free.clear();
        leases.clear();
        scheduleLeaseWake();
        notifyAll();
    }

    private final class Handle implements DataLease {
        private final Owner owner;
        private final DataRow row;
        private final int position;
        private final long generation;
        private final long deadline;

        private Handle(Owner owner, DataRow row, int position, long generation, long deadline) {
            this.owner = owner;
            this.row = row;
            this.position = position;
            this.generation = generation;
            this.deadline = deadline;
        }

        @Override
        public DataRow row() {
            return row;
        }

        @Override
        public int position() {
            return position;
        }

        @Override
        public long generation() {
            return generation;
        }

        @Override
        public boolean active() {
            return ExclusivePool.this.active(this);
        }

        @Override
        public void close() {
            release(this);
        }
    }
}
