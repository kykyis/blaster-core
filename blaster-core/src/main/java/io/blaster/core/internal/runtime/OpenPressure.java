package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import io.blaster.core.run.plan.OpenProfile;
import io.blaster.core.run.result.SchedulingSnapshot.PressureBucket;

/** A fixed ring of one-second buckets on the run clock. */
final class OpenPressure {
    private static final long SECOND = Duration.ofSeconds(1).toNanos();
    private static final int KEEP = 16;

    private final Bucket[] history = new Bucket[KEEP];
    private final OpenProfile profile;
    private final long horizon;
    private final long threshold;

    OpenPressure(OpenProfile profile, Duration threshold) {
        this.profile = profile;
        this.horizon = profile.duration().toNanos();
        this.threshold = threshold == null ? Long.MAX_VALUE : threshold.toNanos();
    }

    void started(long due, long actual) {
        var bucket = bucket(actual / SECOND);
        bucket.started++;
        if (actual - due > threshold) {
            bucket.delayed++;
        }
    }

    void capacityBlocked(long due, long observedAt) {
        long second = due / SECOND;
        if (second >= firstSecond(observedAt)) {
            bucket(second).blocked++;
        }
    }

    void late(long firstSlot, long endSlot, long observedAt) {
        long low = Math.max(firstSecond(observedAt), profile.offsetOf(firstSlot) / SECOND);
        long high = profile.offsetOf(endSlot - 1) / SECOND;
        for (long second = low; second <= high; second++) {
            long first = Math.max(firstSlot, profile.dueBy(second * SECOND - 1));
            long end = Math.min(endSlot, profile.dueBy(lastNanos(second, horizon - 1)));
            if (first < end) {
                bucket(second).late += end - first;
            }
        }
    }

    List<PressureBucket> snapshot(long elapsed) {
        if (elapsed < 0) {
            return List.of();
        }
        long boundary = Math.min(elapsed, horizon - 1);
        var buckets = new ArrayList<PressureBucket>(KEEP);
        for (long second = firstSecond(boundary); second <= boundary / SECOND; second++) {
            var entry = history[(int) (second % KEEP)];
            long due = profile.dueBy(lastNanos(second, boundary)) - profile.dueBy(second * SECOND - 1);
            if (entry == null || entry.second != second) {
                buckets.add(new PressureBucket(second, due, 0, 0, 0, 0));
            } else {
                buckets.add(new PressureBucket(second, due, entry.started, entry.blocked, entry.late, entry.delayed));
            }
        }
        return buckets;
    }

    private long firstSecond(long elapsed) {
        return Math.max(0, Math.min(elapsed, horizon - 1) / SECOND - KEEP + 1);
    }

    private static long lastNanos(long second, long boundary) {
        long first = second * SECOND;
        return first + Math.min(boundary - first, SECOND - 1);
    }

    private Bucket bucket(long second) {
        int index = (int) (second % KEEP);
        var value = history[index];
        if (value == null || value.second != second) {
            value = new Bucket(second);
            history[index] = value;
        }
        return value;
    }

    private static final class Bucket {
        private final long second;
        private long started;
        private long blocked;
        private long late;
        private long delayed;

        private Bucket(long second) {
            this.second = second;
        }
    }
}
