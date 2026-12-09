package io.blaster.core.internal.runtime;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.blaster.core.run.result.VuResult;

import org.junit.jupiter.api.Test;

import static io.blaster.core.internal.runtime.VuAdmission.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class VuAdmissionTest {
    private final VuAdmission admission = new VuAdmission(new Object(), UUID.randomUUID(), 1);
    private final VuResult completed = new VuResult(VuResult.Status.COMPLETED, null, List.of(), List.of(), null);

    @Test
    void retainsSlotUntilThreadExitEvenWhenOutcomeIsReady() throws Exception {
        var release = new CountDownLatch(1);
        var published = new CountDownLatch(1);
        try {
            var first = admission.launch("orders", context -> {
                var vu = new VirtualUser<>(context, () -> completed);
                vu.outcome().thenRun(() -> {
                    published.countDown();
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                    }
                });
                return vu;
            });
            assertEquals(STARTED, first.status());
            assertTrue(published.await(5, TimeUnit.SECONDS));
            assertEquals(AT_CAPACITY, admission.launch("orders", context -> fail()).status());
            assertFalse(admission.confirmExit(1, Duration.ZERO));
        } finally {
            release.countDown();
        }
        assertTrue(admission.confirmExit(1, Duration.ofSeconds(5)));
        assertFalse(admission.confirmExit(1, Duration.ZERO));
    }

    @Test
    void rollsBackFailedStartAndReleasesAThreadThatThrows() throws Exception {
        var cause = new IllegalThreadStateException("Start failed");
        var failed = admission.launch("orders", context -> new VirtualUser<>(work -> new Thread(work) {
            @Override
            public void start() {
                throw cause;
            }
        }, () -> completed));
        assertEquals(START_FAILED, failed.status());
        assertSame(cause, failed.cause());

        var started = admission.launch("orders", context -> new VirtualUser<>(context, () -> {
            if (context.vuId() != 2) {
                throw new AssertionError("Reservation ID was reused");
            }
            throw new IllegalStateException("User failed");
        }));
        assertEquals(STARTED, started.status());
        assertTrue(admission.confirmExit(2, Duration.ofSeconds(5)));
        assertInstanceOf(IllegalStateException.class, assertThrows(java.util.concurrent.CompletionException.class,
                () -> started.user().outcome().toCompletableFuture().join()).getCause());
        admission.close();
        assertEquals(ADMISSION_CLOSED, admission.launch("orders", context -> fail()).status());
    }
}
