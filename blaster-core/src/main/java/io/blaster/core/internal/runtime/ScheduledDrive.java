package io.blaster.core.internal.runtime;

import java.util.List;

import io.blaster.core.run.plan.ArrivalSlots;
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
                lane.finishIfIdle(users, run, now);
            }
            boolean started = false;
            int start = first;
            for (int step = 0; step < lanes.size(); step++) {
                int index = (start + step) % lanes.size();
                if (lanes.get(index).dispatch(users, run, now) == VuAdmission.Status.STARTED) {
                    first = index + 1 == lanes.size() ? 0 : index + 1;
                    started = true;
                }
            }
            if (!started && !run.stopped()) {
                users.awaitAt(next);
            }
        }
    }

    void finishIdleScenarios() {
        long now = users.elapsed();
        for (var lane : lanes) {
            lane.finishIfIdle(users, run, now);
        }
    }

    private static final class Lane {
        private final ScenarioSchedule schedule;
        private final long end;
        private final ArrivalSlots arrivals;
        private long cursor;
        private int retained;
        private boolean finished;

        Lane(ScenarioSchedule schedule) {
            this.schedule = schedule;
            end = schedule.duration().toNanos();
            arrivals = schedule.arrivals();
        }

        void finishIfIdle(UserDrive users, RunControl run, long now) {
            if (!finished && now >= end && run.scenarioIdle(schedule.scenarioId())) {
                finished = true;
                users.finishScenario(schedule.scenarioId());
            }
        }

        long update(RunControl run, long now) {
            if (schedule.closed() != null) {
                retained = run.retireTo(schedule.scenarioId(), run.closedTarget(schedule.scenarioId(), now));
                return now < end ? Math.min(end, run.nextClosedChange(schedule.scenarioId(), now)) : Long.MAX_VALUE;
            }
            if (now >= end) {
                return Long.MAX_VALUE;
            }
            long due = arrivals.dueBy(now);
            return due > cursor ? now : cursor < arrivals.total() ? arrivals.offsetOf(cursor) : end;
        }

        VuAdmission.Status dispatch(UserDrive users, RunControl run, long now) {
            if (now >= end) {
                return VuAdmission.Status.ADMISSION_CLOSED;
            }
            if (schedule.closed() != null) {
                if (retained >= run.closedAdmissionTarget(schedule.scenarioId(), now)) {
                    return VuAdmission.Status.ADMISSION_CLOSED;
                }
                return users.launchScheduled(schedule, -1,
                        () -> users.elapsed() < end
                                && retained < run.closedAdmissionTarget(schedule.scenarioId(), users.elapsed()));
            }

            long due = arrivals.dueBy(now);
            if (due <= cursor) {
                return VuAdmission.Status.ADMISSION_CLOSED;
            }

            boolean current = schedule.currentArrival(due - 1, now);
            long next = current ? due - 1 : due;
            run.scheduledLate(schedule.scenarioId(), cursor, next);
            cursor = next;

            if (!current) {
                return VuAdmission.Status.ADMISSION_CLOSED;
            }

            long dueAt = arrivals.offsetOf(cursor);
            var status = users.launchScheduled(schedule, dueAt, () -> {
                long at = users.elapsed();
                return at < end && schedule.currentArrival(due - 1, at);
            });
            if (status != VuAdmission.Status.ADMISSION_CLOSED) {
                if (status == VuAdmission.Status.AT_CAPACITY) {
                    run.scheduledCapacity(schedule.scenarioId(), dueAt);
                }
                cursor++;
            }
            return status;
        }
    }
}
