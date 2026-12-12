package io.blaster.core.lifecycle;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import io.blaster.api.failure.Failure;
import io.blaster.core.internal.lifecycle.CleanupFailures;

import org.junit.jupiter.api.Test;

import static io.blaster.api.failure.Failure.Phase.BODY;
import static io.blaster.api.failure.Failure.Phase.RESOURCE_CLOSE;
import static org.junit.jupiter.api.Assertions.*;

class ResourceScopeTest {
    @Test
    void closesOnceInReverseOrderAndKeepsAllDiagnostics() {
        var scope = new ResourceScope();
        var cleanup = new CleanupFailures();
        var order = new ArrayList<Integer>();
        var first = new IOException("First resource");
        var second = new IOException("Second resource");
        scope.register(() -> {
            order.add(1);
            throw first;
        });
        scope.register(() -> {
            order.add(2);
            throw second;
        });
        var primary = new Failure("BROKEN", BODY, null);

        scope.closeWith(cleanup.resourceObserver(error -> fail(error)));
        scope.closeWith(cleanup.resourceObserver(error -> fail(error)));
        assertEquals(List.of(2, 1), order);
        assertSame(primary, cleanup.primary(primary));
        assertEquals(List.of(second, first), cleanup.all().stream().map(Failure::cause).toList());
        assertEquals(RESOURCE_CLOSE, cleanup.primary(null).phase());
        assertThrows(IllegalStateException.class, () -> scope.register(() -> {
        }));
    }

    @Test
    void publicCloseClosesEveryResourceOnceWhenOneThrows() throws Exception {
        var scope = new ResourceScope();
        var order = new ArrayList<Integer>();
        var failure = new IOException("Close failed");
        scope.register(() -> order.add(1));
        scope.register(() -> {
            order.add(2);
            throw failure;
        });
        scope.register(() -> order.add(3));

        assertSame(failure, assertThrows(IOException.class, scope::close));
        scope.close();
        assertEquals(List.of(3, 2, 1), order);
    }

    @Test
    void transferredCloseContinuesEvenWhenFatalReportingThrows() {
        var scope = new ResourceScope();
        var order = new ArrayList<Integer>();
        var failure = new LinkageError("Close failed");
        var reporting = new IllegalStateException("Reporting failed");
        scope.register(() -> order.add(1));
        scope.register(() -> {
            order.add(2);
            throw failure;
        });

        var owner = scope.transferToRun();
        var cleanup = new CleanupFailures();
        owner.closeWith(cleanup.resourceObserver(error -> {
            throw reporting;
        }));
        owner.closeWith(cleanup.resourceObserver(error -> fail(error)));
        assertEquals(List.of(2, 1), order);
        assertEquals(List.of(failure, reporting), cleanup.all().stream().map(Failure::cause).toList());
    }

    @Test
    void reportsEachCloseBeforeTheNextAndContinuesAfterObserverFailure() {
        var scope = new ResourceScope();
        var events = new ArrayList<String>();
        var resourceFailure = new IOException();
        var observerFailure = new IllegalStateException();
        var last = scope.register(() -> events.add("last"));
        var first = scope.register(() -> {
            events.add("first");
            throw resourceFailure;
        });

        assertThrows(NullPointerException.class, () -> scope.closeWith(null));
        var owner = scope.transferToRun();
        assertThrows(IllegalStateException.class, () -> scope.closeWith((resource, failure) -> fail()));
        var thrown = assertThrows(IllegalStateException.class, () -> owner.closeWith((resource, failure) -> {
            assertFalse(Thread.holdsLock(scope));
            if (resource == first) {
                assertSame(resourceFailure, failure);
                events.add("failed");
                throw observerFailure;
            }

            assertSame(last, resource);
            assertNull(failure);
            events.add("closed");
        }));

        assertSame(observerFailure, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertEquals(List.of("first", "failed", "last", "closed"), events);
        owner.closeWith((resource, failure) -> fail());
    }
}
