package io.blaster.core.run.result;

import io.blaster.core.internal.runtime.ResultCounter;

/** Counts finalized operations independently of any retained diagnostic sample. */
public record ResultCounts(long succeeded, long failed, long cancelled) {
    public long total() {
        return succeeded + failed + cancelled;
    }

    static ResultCounts ofIterations(Iterable<IterationResult> iterations) {
        var counter = new ResultCounter();
        for (var iteration : iterations) {
            counter.record(iteration);
        }
        return counter.snapshot();
    }
}
