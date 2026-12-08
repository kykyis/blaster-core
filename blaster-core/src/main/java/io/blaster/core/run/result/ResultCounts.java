package io.blaster.core.run.result;

/** Counts finalized operations independently of any retained diagnostic sample. */
public record ResultCounts(long succeeded, long failed, long cancelled) {
    public long total() {
        return succeeded + failed + cancelled;
    }

    static ResultCounts ofIterations(Iterable<IterationResult> iterations) {
        long succeeded = 0;
        long failed = 0;
        long cancelled = 0;
        for (var iteration : iterations) {
            switch (iteration.status()) {
                case SUCCESS -> succeeded++;
                case FAILED -> failed++;
                case CANCELLED -> cancelled++;
            }
        }
        return new ResultCounts(succeeded, failed, cancelled);
    }
}
