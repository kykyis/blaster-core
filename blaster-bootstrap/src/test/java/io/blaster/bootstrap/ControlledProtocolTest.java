package io.blaster.bootstrap;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import static io.blaster.bootstrap.ControlledProtocol.Fault.*;
import static io.blaster.bootstrap.ControlledProtocol.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

class ControlledProtocolTest {
    @Test
    void providerOwnsTransportAndCleansUpFailedClientOpening() throws Exception {
        var protocol = new ControlledProtocol(NONE);
        var transport = protocol.openTransport();
        var client = transport.openClient("first", 1);

        assertThrows(IllegalStateException.class, () -> transport.openClient("broken", -1));
        client.close();
        transport.close();

        assertThrows(IllegalStateException.class, () -> transport.openClient("late", 1));
        assertEquals(List.of("open transport", "open first", "open broken", "close broken",
                "close first", "close transport"), protocol.events);
        assertEquals(protocol.opened, protocol.released);
    }

    @Test
    void lifecycleDetectsForwardRollback() {
        lifecycle(NONE);
        assertThrows(AssertionError.class, () -> lifecycle(CLOSE_FORWARD));
    }

    private void lifecycle(ControlledProtocol.Fault fault) {
        var protocol = new ControlledProtocol(fault);
        var first = protocol.open("first");
        var second = protocol.open("second");
        var failure = new IllegalStateException("third opening failed");

        var actual = assertThrows(IllegalStateException.class, () -> {
            try {
                throw failure;
            } finally {
                protocol.rollback(List.of(first, second));
            }
        });

        assertSame(failure, actual);
        assertEquals(List.of("open first", "open second", "close second", "close first"), protocol.events);
        assertThrows(IllegalStateException.class, () -> first.start(10));
    }

    @Test
    void concurrencyDetectsSharedUserSession() throws Exception {
        concurrency(NONE);
        assertThrows(AssertionError.class, () -> concurrency(WRONG_USER));
    }

    private void concurrency(ControlledProtocol.Fault fault) throws Exception {
        var protocol = new ControlledProtocol(fault);
        var client = protocol.open("client");
        var first = protocol.openUser("first", null);
        var second = protocol.openUser("second", first);

        assertNotSame(first.session, second.session);

        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var work = new FutureTask<>(() -> {
            var waiting = second.session.start(10);
            entered.countDown();

            assertTrue(resume.await(5, TimeUnit.SECONDS));
            waiting.complete();

            return waiting.outcome;
        });

        Thread.ofVirtual().start(work);

        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            first.session.close();

            assertFalse(client.closed);
            assertFalse(second.session.closed);
        } finally {
            resume.countDown();
        }

        assertEquals(SUCCESS, work.get(5, TimeUnit.SECONDS));

        second.session.close();
        client.close();
    }

    @Test
    void cancellationDetectsLatePublication() {
        cancellation(NONE);
        assertThrows(AssertionError.class, () -> cancellation(LATE_COMPLETION));
    }

    private void cancellation(ControlledProtocol.Fault fault) {
        var protocol = new ControlledProtocol(fault);
        var client = protocol.open("client");
        var before = protocol.new Operation(10);
        before.cancel();
        client.start(before);

        assertEquals(CANCELLED, before.outcome);
        assertEquals(List.of("open client"), protocol.events);

        var cancelled = client.start(10);

        cancelled.cancel();
        cancelled.complete();

        assertEquals(CANCELLED, cancelled.outcome);
        assertEquals(1, cancelled.publications);

        var completed = client.start(10);
        completed.complete();
        completed.cancel();

        assertEquals(SUCCESS, completed.outcome);
        assertEquals(1, completed.publications);
        client.close();
    }

    @Test
    void timeoutDetectsExpiredIoStart() {
        timeout(NONE);
        assertThrows(AssertionError.class, () -> timeout(EXPIRED_START));
    }

    private void timeout(ControlledProtocol.Fault fault) {
        var protocol = new ControlledProtocol(fault);
        var client = protocol.open("client");
        protocol.now = 10;

        var expired = client.start(10);

        assertEquals(TIMED_OUT, expired.outcome);
        assertEquals(List.of("open client"), protocol.events);

        var waiting = client.start(20);
        protocol.now = 20;
        waiting.cancel();
        waiting.timeout();

        assertEquals(TIMED_OUT, waiting.outcome);

        var completed = client.start(30);
        completed.complete();
        protocol.now = 30;
        completed.timeout();

        assertEquals(SUCCESS, completed.outcome);
        assertEquals(1, completed.publications);
        client.close();
    }

    @Test
    void resourcesDetectDoubleRelease() {
        resources(NONE);
        assertThrows(AssertionError.class, () -> resources(DOUBLE_RELEASE));
    }

    private void resources(ControlledProtocol.Fault fault) {
        var protocol = new ControlledProtocol(fault);
        var shared = protocol.open("shared");
        var first = protocol.openUser("first", null);
        var second = protocol.openUser("second", first);

        first.session.start(10).cancel();
        first.session.close();
        first.session.close();

        assertFalse(shared.closed);
        assertFalse(second.session.closed);

        var pending = second.session.start(10);
        protocol.now = 10;
        pending.timeout();
        second.session.close();
        shared.close();

        assertEquals(protocol.opened, protocol.released);
        assertEquals(List.of("open shared", "open first", "open second", "io first", "close first",
                "io second", "close second", "close shared"), protocol.events);
    }
}
