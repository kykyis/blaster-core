package io.blaster.spi;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Consumer;

/** Live user budget and cancellation for session acquisition and operations. */
public interface SessionContext {
    /** Check before acquisition, I/O and each wait. Empty means unlimited. */
    Optional<Duration> remainingBudget();

    enum Cancellation {
        RUN_STOP, VU_DEADLINE, INTERRUPTED
    }

    /**
     * Register one wait on the owner before starting I/O. A cancelled user cannot
     * start another operation. The callback may only signal a thread-safe wakeup.
     * It must not block, close the session or wait for the owner.
     */
    Operation begin(Consumer<Cancellation> wakeup) throws InterruptedException;

    interface Operation extends AutoCloseable {
        /**
         * Unregister and select the terminal result once. Empty means completion
         * won. A late callback must discard its result and release its own resources.
         */
        Optional<Cancellation> finish();

        @Override
        default void close() {
            finish();
        }
    }
}
