package io.blaster.core.run.result;

/** Exact counts of confirmed exits and the number of omitted diagnostic records. */
public record VuHistory(ResultCounts exits, long omittedUsers, long omittedCleanupFailures) {
    static VuHistory of(Iterable<VuResult> users) {
        long succeeded = 0;
        long failed = 0;
        long cancelled = 0;
        for (var user : users) {
            switch (user.status()) {
                case COMPLETED -> succeeded++;
                case FAILED -> failed++;
                case CANCELLED -> cancelled++;
            }
        }
        return new VuHistory(new ResultCounts(succeeded, failed, cancelled), 0, 0);
    }
}
