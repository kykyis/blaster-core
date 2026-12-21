package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.Optional;

import io.blaster.core.run.plan.ClosedRevision;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.AppliedRevision;
import io.blaster.core.run.result.RevisionDecision;
import io.blaster.core.run.result.RevisionDecision.Status;

/** Run-owned state for one closed curve and at most one waiting target update. */
final class ClosedTarget {
    private final ScenarioSchedule schedule;
    private final long horizon;
    private ClosedRevision pending;
    private long revision;
    private long activatesAt;
    private AppliedRevision applied;
    private int peak;

    static ClosedTarget forSchedule(ScenarioSchedule schedule) {
        var profile = schedule.closed();
        if (profile == null) {
            return null;
        }

        return new ClosedTarget(schedule, profile.duration().toNanos(), schedule.peakTarget());
    }

    private ClosedTarget(ScenarioSchedule schedule, long horizon, int peak) {
        this.schedule = schedule;
        this.horizon = horizon;
        this.peak = peak;
    }

    RevisionDecision accept(ClosedRevision command, int cap, long now) {
        if (!schedule.independentClosed()) {
            return decision(Status.UNSUPPORTED_PROFILE);
        }
        if (command.expectedRevision() != revision) {
            return decision(Status.STALE_REVISION);
        }
        if (pending != null) {
            return decision(Status.PENDING);
        }
        if (command.targetUsers() < 0 || command.targetUsers() > cap) {
            return decision(Status.INVALID_TARGET);
        }

        long offset;
        try {
            offset = command.effectiveFrom().toNanos();
        } catch (ArithmeticException tooLarge) {
            return decision(Status.INVALID_OFFSET);
        }
        if (offset <= now || offset >= horizon) {
            return decision(Status.INVALID_OFFSET);
        }

        pending = command;
        activatesAt = offset;
        revision++;
        return decision(Status.ACCEPTED);
    }

    private RevisionDecision decision(Status status) {
        return new RevisionDecision(status, revision);
    }

    void advance(long now) {
        if (pending != null && now >= activatesAt && now < horizon) {
            applied = new AppliedRevision(revision, pending.effectiveFrom(), Duration.ofNanos(now),
                    pending.targetUsers());
            peak = Math.max(peak, pending.targetUsers());
            pending = null;
        }
    }

    int at(long elapsed) {
        if (elapsed < 0 || elapsed >= horizon) {
            return 0;
        }
        return applied == null ? schedule.targetAt(elapsed) : applied.targetUsers();
    }

    int forAdmission(long elapsed) {
        return pending != null && elapsed >= activatesAt ? 0 : at(elapsed);
    }

    long nextChange(long elapsed) {
        long next = applied == null ? schedule.closed().nextChangeAfter(elapsed) : horizon;
        return pending == null ? next : Math.min(next, activatesAt);
    }

    int peak() {
        return peak;
    }

    Optional<AppliedRevision> applied() {
        return Optional.ofNullable(applied);
    }
}
