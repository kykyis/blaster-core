package io.blaster.http.netty.internal.connection;

import java.util.ArrayList;
import java.util.concurrent.TimeUnit;

import io.blaster.http.netty.internal.shutdown.CloseFailures;

import io.netty.util.concurrent.DefaultPromise;
import io.netty.util.concurrent.GlobalEventExecutor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NioShutdownTest {
    @Test
    void reportsTimeoutAndStillAttemptsLaterCleanup() {
        var termination = new DefaultPromise<Void>(GlobalEventExecutor.INSTANCE) {
            @Override
            public boolean awaitUninterruptibly(long timeout, TimeUnit unit) {
                assertEquals(5, timeout);
                assertEquals(TimeUnit.SECONDS, unit);
                return false;
            }
        };
        var calls = new ArrayList<String>();
        var failures = new CloseFailures();

        failures.run(() -> NioResources.awaitTermination(termination));
        failures.run(() -> {
            calls.add("later cleanup");
            throw new IllegalStateException("later failure");
        });

        var failure = assertThrows(IllegalStateException.class, failures::throwIfAny);
        assertEquals("HTTP event loop shutdown timed out", failure.getCause().getMessage());
        assertEquals("later failure", failure.getSuppressed()[0].getMessage());
        assertEquals(1, calls.size());
    }

    @Test
    void reportsFailedTerminationAndAcceptsSuccessfulTermination() {
        var cause = new IllegalStateException("shutdown failed");
        var failed = new DefaultPromise<Void>(GlobalEventExecutor.INSTANCE);
        failed.setFailure(cause);
        var succeeded = new DefaultPromise<Void>(GlobalEventExecutor.INSTANCE);
        succeeded.setSuccess(null);

        var failure = assertThrows(IllegalStateException.class, () -> NioResources.awaitTermination(failed));
        assertEquals("HTTP event loop shutdown failed", failure.getMessage());
        assertSame(cause, failure.getCause());
        assertDoesNotThrow(() -> NioResources.awaitTermination(succeeded));
    }
}
