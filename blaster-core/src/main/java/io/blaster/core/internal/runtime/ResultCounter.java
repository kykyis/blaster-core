package io.blaster.core.internal.runtime;

import io.blaster.core.run.result.IterationResult;
import io.blaster.core.run.result.ResultCounts;

public final class ResultCounter {
    private long succeeded;
    private long failed;
    private long cancelled;

    public void record(boolean success, boolean cancellation) {
        if (cancellation) {
            cancelled++;
        } else if (success) {
            succeeded++;
        } else {
            failed++;
        }
    }

    public void record(IterationResult iteration) {
        record(iteration.succeeded(), iteration.status() == IterationResult.Status.CANCELLED);
    }

    public long total() {
        return succeeded + failed + cancelled;
    }

    public ResultCounts snapshot() {
        return new ResultCounts(succeeded, failed, cancelled);
    }
}
