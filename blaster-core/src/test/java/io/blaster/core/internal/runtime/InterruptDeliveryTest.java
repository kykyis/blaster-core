package io.blaster.core.internal.runtime;

import java.io.IOException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.spi.AbstractInterruptibleChannel;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.core.internal.time.ManualDeadlineTimer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InterruptDeliveryTest {
    @Test
    void reportsRuntimeFailureToOwnerWithoutRetrying() throws Exception {
        verifyFailure(new IllegalStateException("channel close"));
    }

    @Test
    void reportsErrorToOwnerAndUncaughtHandlerWithoutRetrying() throws Exception {
        var failure = new AssertionError("channel close");
        var uncaught = verifyFailure(failure);

        assertSame(failure, uncaught);
    }

    private static Throwable verifyFailure(Throwable failure) throws Exception {
        try (var timer = new ManualDeadlineTimer()) {
            var run = new RunControl(UUID.randomUUID(), 1, timer.clock, timer, 0, 100);
            var user = new VuControl(run);

            var entered = new CountDownLatch(1);
            var attempts = new AtomicInteger();
            var channel = new FailingChannel(failure, attempts);

            var cleanup = new CompletableFuture<String>();
            var owner = blockingChannelOwner(channel, entered, user, cleanup);
            var uncaught = new CompletableFuture<Throwable>();
            var helper = new AtomicReference<Thread>();

            user.arm(owner, timer);
            owner.start();
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                var signal = user.reserveSignal("RUN_STOP");
                assertNotNull(signal);
                signal.submit(task -> helper.set(Thread.ofPlatform()
                        .uncaughtExceptionHandler((thread, error) -> uncaught.complete(error))
                        .start(task)));

                assertEquals("RUN_STOP", cleanup.get(5, TimeUnit.SECONDS));
                assertTrue(helper.get().join(Duration.ofSeconds(5)));
                assertSame(helper.get(), channel.closeStarted.getNow(null));
                assertNull(user.reserveSignal("RUN_STOP"));
                assertEquals(1, attempts.get());

                var errors = run.finish();
                assertEquals(1, errors.size());
                assertEquals("INTERRUPT_DELIVERY_FAILED", errors.getFirst().reason());
                assertSame(failure, errors.getFirst().cause());

                return uncaught.getNow(null);
            } finally {
                owner.interrupt();
                assertTrue(owner.join(Duration.ofSeconds(5)));
            }
        }
    }

    private static Thread blockingChannelOwner(FailingChannel channel, CountDownLatch entered, VuControl user,
            CompletableFuture<String> cleanup) {
        return Thread.ofPlatform().unstarted(() -> {
            try {
                channel.block(entered);
                cleanup.completeExceptionally(new AssertionError("Channel was not interrupted"));
            } catch (ClosedByInterruptException expected) {
                cleanup.complete(user.enterCleanup());
            } catch (Exception unexpected) {
                cleanup.completeExceptionally(unexpected);
            }
        });
    }

    private static final class FailingChannel extends AbstractInterruptibleChannel {
        private final Throwable failure;
        private final AtomicInteger attempts;
        private final CompletableFuture<Thread> closeStarted = new CompletableFuture<>();

        private FailingChannel(Throwable failure, AtomicInteger attempts) {
            this.failure = failure;
            this.attempts = attempts;
        }

        private void block(CountDownLatch entered) throws IOException {
            begin();
            try {
                entered.countDown();

                // An interruptible wait can exit and unregister the channel before the helper closes it.
                closeStarted.orTimeout(10, TimeUnit.SECONDS).join();
            } finally {
                end(false);
            }
        }

        @Override
        protected void implCloseChannel() {
            attempts.incrementAndGet();
            closeStarted.complete(Thread.currentThread());

            if (failure instanceof Error error) {
                throw error;
            }
            throw (RuntimeException) failure;
        }
    }
}
