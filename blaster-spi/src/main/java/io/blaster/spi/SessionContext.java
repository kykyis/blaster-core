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
     * It must not block, close the session or wait for the owner. A reserved
     * callback may run after finish returns, so its target must remain safe.
     * Registration is forbidden during cleanup, including user teardown.
     */
    Operation begin(Consumer<Cancellation> wakeup) throws InterruptedException;

    interface Operation extends AutoCloseable {
        /**
         * Unregister and select the terminal result once. Empty means completion
         * won. A late callback must discard its result and release its own resources.
         * This does not revoke a wakeup already reserved for delivery.
         */
        Optional<Cancellation> finish();

        @Override
        default void close() {
            finish();
        }
    }
}
