package io.blaster.spi;

import java.time.Duration;
import java.util.Optional;

/** Live user budget. Check before acquisition, I/O and each wait. Empty means unlimited. */
public interface SessionContext {
    Optional<Duration> remainingBudget();
}
