package io.blaster.core.lifecycle;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import io.blaster.api.Failure;
import io.blaster.core.internal.lifecycle.CleanupFailures;
import org.junit.jupiter.api.Test;

import static io.blaster.api.Failure.Phase.BODY;
import static io.blaster.api.Failure.Phase.RESOURCE_CLOSE;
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

        scope.drain(resource -> cleanup.closeResource(resource, error -> fail(error)));
        scope.drain(resource -> cleanup.closeResource(resource, error -> fail(error)));
        assertEquals(List.of(2, 1), order);
        assertSame(primary, cleanup.primary(primary));
        assertEquals(List.of(second, first), cleanup.all().stream().map(Failure::cause).toList());
        assertEquals(RESOURCE_CLOSE, cleanup.primary(null).phase());
        assertThrows(IllegalStateException.class, () -> scope.register(() -> {}));
    }
}
