package io.blaster.core;

/** Counts finalized operations independently of any retained diagnostic sample. */
public record ResultCounts(long succeeded, long failed, long cancelled) {
    public long total() {
        return succeeded + failed + cancelled;
    }

    static ResultCounts ofIterations(Iterable<IterationResult> iterations) {
        var counter = new Counter();
        for (var iteration : iterations) {
            counter.record(iteration);
        }
        return counter.snapshot();
    }

    static final class Counter {
        private long succeeded;
        private long failed;
        private long cancelled;

        void record(boolean success, boolean cancellation) {
            if (cancellation) {
                cancelled++;
            } else if (success) {
                succeeded++;
            } else {
                failed++;
            }
        }

        void record(IterationResult iteration) {
            record(iteration.succeeded(), iteration.status() == IterationResult.Status.CANCELLED);
        }

        long total() {
            return succeeded + failed + cancelled;
        }

        ResultCounts snapshot() {
            return new ResultCounts(succeeded, failed, cancelled);
        }
    }
}
