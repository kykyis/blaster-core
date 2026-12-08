package io.blaster.api.action;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.context.UserContext;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static org.junit.jupiter.api.Assertions.*;

class ActionTest {
    private final AtomicInteger calls = new AtomicInteger();

    @Test
    void keepsTheCallbackDeferredAndReusable() throws Exception {
        Action<Long> action = action("read", this::readUser);
        assertEquals("read", action.name());
        assertEquals(0, calls.get());
        assertEquals(1L, action.body().run(new UserContext(UUID.randomUUID(), "scenario", 1)));
        assertEquals(2L, action.body().run(new UserContext(UUID.randomUUID(), "scenario", 2)));
        assertEquals(2, calls.get());
    }

    @Test
    void requiresANonBlankNameAndBody() {
        assertThrows(IllegalArgumentException.class, () -> action(" ", user -> null));
        assertThrows(NullPointerException.class, () -> action("read", null));
    }

    private long readUser(UserContext user) throws IOException {
        calls.incrementAndGet();
        return user.vuId();
    }
}
