package io.blaster.core.internal.lifecycle;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RejectedSubmissionTest {
    @Test
    void runsRejectedWorkIndependentlyAndOnlyOnce() throws Exception {
        var calls = new AtomicInteger();
        var worker = new CompletableFuture<Thread>();
        var executor = RejectedSubmission.withFallback(task -> {
            throw new RejectedExecutionException();
        });

        executor.execute(() -> {
            calls.incrementAndGet();
            worker.complete(Thread.currentThread());
        });

        var thread = worker.get(5, TimeUnit.SECONDS);
        assertNotSame(Thread.currentThread(), thread);
        assertTrue(thread.isDaemon());
        assertEquals(1, calls.get());
    }

    @Test
    void propagatesUnexpectedSubmissionFailuresWithoutRetrying() {
        var failure = new IllegalStateException();
        var executor = RejectedSubmission.withFallback(task -> {
            throw failure;
        });

        assertSame(failure, assertThrows(IllegalStateException.class, () -> executor.execute(() -> fail())));
    }
}
