package io.blaster.core;

import io.blaster.api.Failure;

/** Limits the first diagnostic records retained by a run. */
public record HistorySettings(int actionSamples, int iterationSamplesPerUser, boolean retainPayloads) {
    public static final HistorySettings DEFAULT = new HistorySettings(32, 16, false);

    public HistorySettings {
        if (actionSamples < 0 || iterationSamplesPerUser < 0) {
            throw new IllegalArgumentException("History limits must be non-negative");
        }
    }

    public static HistorySettings debug(int actionSamples, int iterationSamplesPerUser) {
        return new HistorySettings(actionSamples, iterationSamplesPerUser, true);
    }

    static Failure summarize(Failure failure) {
        var check = failure.check();
        var summary = new Failure(failure.reason(), failure.phase(), null);
        return check == null ? summary : summary.withCheck(new Failure.CheckDiagnostic(check.name(), null));
    }
}
