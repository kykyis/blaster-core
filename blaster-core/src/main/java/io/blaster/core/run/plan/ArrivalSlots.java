package io.blaster.core.run.plan;

import java.time.Duration;

/** A finite ordered series of arrival offsets on the run clock. */
public interface ArrivalSlots {
    Duration duration();

    long total();

    long dueBy(long elapsedNanos);

    long offsetOf(long slot);
}
