package io.blaster.core.run.result;

import java.time.Duration;

/** Latest closed target update that the coordinator actually activated. */
public record AppliedRevision(long revision, Duration requestedOffset, Duration appliedOffset, int targetUsers) {
}
