package io.blaster.core.lifecycle;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import io.blaster.api.failure.Failure;
import io.blaster.core.internal.lifecycle.CleanupFailures;
import io.blaster.core.internal.lifecycle.ResourceScopeAccess;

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

        ResourceScopeAccess.close(scope, cleanup, error -> fail(error));
        ResourceScopeAccess.close(scope, cleanup, error -> fail(error));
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
        ResourceScopeAccess.close(owner, cleanup, error -> {
            throw reporting;
        });
        ResourceScopeAccess.close(owner, cleanup, error -> fail(error));
        assertEquals(List.of(2, 1), order);
        assertEquals(List.of(failure, reporting), cleanup.all().stream().map(Failure::cause).toList());
    }
}
