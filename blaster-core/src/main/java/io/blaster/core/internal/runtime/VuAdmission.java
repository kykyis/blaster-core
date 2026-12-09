package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.LongConsumer;

import io.blaster.api.context.UserContext;
import io.blaster.core.internal.time.NanoClock;
import io.blaster.core.run.result.VuResult;

public final class VuAdmission {
    public enum Status {
        STARTED, AT_CAPACITY, ADMISSION_CLOSED, START_FAILED
    }

    public record Result(Status status, VirtualUser<VuResult> user, Throwable cause, long id) {
        Result(Status status) {
            this(status, null, null, 0);
        }
    }

    private final Object lock;
    private final UUID runId;
    private final int limit;
    private final NanoClock clock;
    private final Map<Long, VirtualUser<VuResult>> active = new LinkedHashMap<>();
    private long nextId;
    private boolean open = true;

    VuAdmission(Object lock, UUID runId, int limit) {
        this(lock, runId, limit, NanoClock.system());
    }

    VuAdmission(Object lock, UUID runId, int limit, NanoClock clock) {
        this.clock = clock;
        if (limit < 1) {
            throw new IllegalArgumentException("Slot limit must be positive");
        }
        this.lock = lock;
        this.runId = runId;
        this.limit = limit;
    }

    public Result launch(String scenarioId, Function<UserContext, VirtualUser<VuResult>> factory) {
        return launch(scenarioId, (user, reservedAt) -> factory.apply(user));
    }

    public Result launch(String scenarioId, BiFunction<UserContext, Long, VirtualUser<VuResult>> factory) {
        return launch(scenarioId, () -> true, factory);
    }

    Result launch(String scenarioId, BooleanSupplier eligible,
            BiFunction<UserContext, Long, VirtualUser<VuResult>> factory) {
        return launch(scenarioId, eligible, factory, ignored -> {
        }, () -> {
        });
    }

    Result launch(String scenarioId, BooleanSupplier eligible,
            BiFunction<UserContext, Long, VirtualUser<VuResult>> factory,
            LongConsumer onStarted, Runnable onStartFailed) {
        long id;
        long reservedAt;
        synchronized (lock) {
            if (!open || !eligible.getAsBoolean()) {
                return new Result(Status.ADMISSION_CLOSED);
            }
            if (active.size() == limit) {
                return new Result(Status.AT_CAPACITY);
            }
            id = ++nextId;
            reservedAt = clock.now();
            active.put(id, null);
        }
        boolean started = false;
        try {
            var vu = factory.apply(new UserContext(runId, scenarioId, id), reservedAt);
            synchronized (lock) {
                if (!open || !eligible.getAsBoolean()) {
                    return new Result(Status.ADMISSION_CLOSED, null, null, id);
                }
                active.put(id, vu);
                vu.start();
                started = true;
                onStarted.accept(clock.now());
            }
            return new Result(Status.STARTED, vu, null, id);
        } catch (RuntimeException | Error failure) {
            if (started) {
                throw failure;
            }
            synchronized (lock) {
                onStartFailed.run();
            }
            return new Result(Status.START_FAILED, null, failure, id);
        } finally {
            if (!started) {
                synchronized (lock) {
                    active.remove(id);
                }
            }
        }
    }

    public List<Long> activeIds() {
        synchronized (lock) {
            return List.copyOf(active.keySet());
        }
    }

    void close() {
        synchronized (lock) {
            open = false;
        }
    }

    boolean confirmExit(long id, Duration timeout) throws InterruptedException {
        VirtualUser<VuResult> user;
        synchronized (lock) {
            user = active.get(id);
        }
        if (user == null || !user.join(timeout)) {
            return false;
        }
        return release(id, user);
    }

    boolean release(long id, VirtualUser<VuResult> user) {
        synchronized (lock) {
            return active.remove(id, user);
        }
    }
}
