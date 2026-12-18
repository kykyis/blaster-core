package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.blaster.api.data.DataRow;
import io.blaster.core.internal.ThreadStartFailures;
import io.blaster.core.internal.time.ManualDeadlineTimer;
import io.blaster.spi.data.DataCursor;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InterruptSubmissionTest {
    @Test
    void failedMiddleSignalReleasesCleanupAndStillCancelsPeersAndPools() throws Exception {
        try (var timer = new ManualDeadlineTimer(); var failures = new ThreadStartFailures()) {
            var run = new RunControl(UUID.randomUUID(), 3, timer.clock, timer, 0, 100);
            var users = List.of(new VuControl(run), new VuControl(run), new VuControl(run));
            var release = new CountDownLatch(1);
            var owners = users.stream().map(user -> owner(release)).toList();
            var cancelled = new CountDownLatch(1);
            try (var cursor = run.poolCancellation().track(cursor(cancelled))) {
                for (int i = 0; i < users.size(); i++) {
                    users.get(i).arm(owners.get(i), timer);
                    run.register(i + 1, users.get(i));
                }

                run.stop();
                failures.arm(1);
                assertTrue(timer.runNextReady());
                for (var user : users) {
                    assertCleanup(user, "RUN_STOP");
                }

                assertTrue(cancelled.await(5, TimeUnit.SECONDS));
                assertTrue(owners.getFirst().join(Duration.ofSeconds(5)));
                assertTrue(owners.get(1).isAlive());
                assertTrue(owners.getLast().join(Duration.ofSeconds(5)));
                assertFailure(run, failures);
            } finally {
                release.countDown();
                for (var owner : owners) {
                    assertTrue(owner.join(Duration.ofSeconds(5)));
                }
            }
        }
    }

    @Test
    void failedDeadlineSignalReleasesCleanupWithoutRetryingDuringTeardown() throws Exception {
        try (var timer = new ManualDeadlineTimer(); var failures = new ThreadStartFailures()) {
            var run = new RunControl(UUID.randomUUID(), 1, timer.clock, timer, 0, 100);
            var user = new VuControl(run, timer.clock, 0, Duration.ofNanos(10));
            user.arm(Thread.currentThread(), timer);
            timer.advance(10);
            failures.arm(0);
            assertTrue(timer.runNextReady());

            assertCleanup(user, "VU_DEADLINE");
            assertNull(user.reserveSignal("RUN_STOP"));
            assertFalse(Thread.currentThread().isInterrupted());
            assertFailure(run, failures);
        }
    }

    private static void assertCleanup(VuControl user, String expected) throws Exception {
        var result = new CompletableFuture<String>();
        Thread.startVirtualThread(() -> result.complete(user.enterCleanup()));
        assertEquals(expected, result.get(5, TimeUnit.SECONDS));
    }

    private static void assertFailure(RunControl run, ThreadStartFailures failures) {
        var errors = run.finish();
        assertEquals(1, errors.size());
        assertSame(failures.rejection, errors.getFirst().cause());
        assertArrayEquals(new Throwable[]{failures.fallback}, failures.rejection.getSuppressed());
    }

    private static Thread owner(CountDownLatch release) {
        return Thread.startVirtualThread(() -> {
            try {
                release.await(15, TimeUnit.SECONDS);
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static DataCursor cursor(CountDownLatch cancelled) {
        return new DataCursor() {
            @Override
            public Optional<DataRow> read() {
                throw new AssertionError();
            }

            @Override
            public void requestCancel() {
                cancelled.countDown();
            }

            @Override
            public void close() {
            }
        };
    }
}
