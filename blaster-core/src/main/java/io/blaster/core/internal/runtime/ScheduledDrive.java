package io.blaster.core.internal.runtime;

import java.util.List;

import io.blaster.core.run.plan.ScenarioSchedule;

/** Orders independent admission streams on the coordinator that owns the shared VU slots. */
final class ScheduledDrive {
    private final UserDrive users;
    private final RunControl run;
    private final List<Lane> lanes;
    private int first;

    ScheduledDrive(UserDrive users, RunControl run, List<ScenarioSchedule> schedules) {
        this.users = users;
        this.run = run;
        lanes = schedules.stream().map(Lane::new).toList();
    }

    void run(long end) {
        while (!run.stopped() && users.elapsed() < end) {
            long now = users.elapsed();
            long next = end;
            for (var lane : lanes) {
                next = Math.min(next, lane.update(run, now));
            }
            boolean started = false;
            int start = first;
            for (int step = 0; step < lanes.size(); step++) {
                int index = (start + step) % lanes.size();
                if (lanes.get(index).dispatch(users, now) == VuAdmission.Status.STARTED) {
                    first = index + 1 == lanes.size() ? 0 : index + 1;
                    started = true;
                }
            }
            if (!started && !run.stopped()) {
                users.awaitAt(next);
            }
        }
    }

    private static final class Lane {
        private final ScenarioSchedule schedule;
        private final long end;
        private long cursor;
        private int retained;

        Lane(ScenarioSchedule schedule) {
            this.schedule = schedule;
            end = schedule.duration().toNanos();
        }

        long update(RunControl run, long now) {
            if (schedule.closed() != null) {
                retained = run.retireTo(schedule.scenarioId(), schedule.closed().targetAt(now));
                return now < end ? schedule.closed().nextChangeAfter(now) : Long.MAX_VALUE;
            }
            if (now >= end) {
                return Long.MAX_VALUE;
            }
            long due = schedule.open().dueBy(now);
            return due > cursor ? now : cursor < schedule.open().total() ? schedule.open().offsetOf(cursor) : end;
        }

        VuAdmission.Status dispatch(UserDrive users, long now) {
            if (now >= end) {
                return VuAdmission.Status.ADMISSION_CLOSED;
            }
            if (schedule.closed() != null) {
                if (retained >= schedule.closed().targetAt(now)) {
                    return VuAdmission.Status.ADMISSION_CLOSED;
                }
                return users.launchScheduled(schedule,
                        () -> users.elapsed() < end && retained < schedule.closed().targetAt(users.elapsed()));
            }
            long due = schedule.open().dueBy(now);
            if (due <= cursor) {
                return VuAdmission.Status.ADMISSION_CLOSED;
            }
            cursor = due - 1;
            var status = users.launchScheduled(schedule, () -> {
                long at = users.elapsed();
                return at < end && schedule.open().dueBy(at) == due;
            });
            if (status != VuAdmission.Status.ADMISSION_CLOSED) {
                cursor++;
            }
            return status;
        }
    }
}
