package io.blaster.core.run.result;

/** Admission decision for a future target change. Accepted changes are activated by the scheduler. */
public record RevisionDecision(Status status, long revision) {
    public enum Status {
        ACCEPTED, UNKNOWN_SCENARIO, UNSUPPORTED_PROFILE, STALE_REVISION, PENDING, INVALID_TARGET, INVALID_OFFSET, NOT_RUNNING
    }
}
