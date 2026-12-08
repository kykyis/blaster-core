package io.blaster.api.context;

import java.util.UUID;


import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UserVariablesTest {
    @Test
    void distinguishesMissingNullAndValueAndChecksTheDeclaredType() {
        var vars = new UserVariables().local();
        assertFalse(vars.get("user", String.class).present());

        vars.put("user", String.class, null);
        assertTrue(vars.get("user", String.class).present());
        assertNull(vars.get("user", String.class).value());
        var mismatch = assertThrows(IllegalArgumentException.class, () -> vars.get("user", Integer.class));
        assertTrue(mismatch.getMessage().contains("user"));
        assertTrue(mismatch.getMessage().contains(String.class.getName()));
        assertTrue(mismatch.getMessage().contains(Integer.class.getName()));
        assertThrows(IllegalArgumentException.class, () -> vars.put("user", Integer.class, 1));

        vars.put("user", String.class, "Alice");
        assertEquals("Alice", vars.get("user", String.class).value());
        assertTrue(vars.remove("user"));
        assertFalse(vars.get("user", String.class).present());
        assertThrows(IllegalArgumentException.class, () -> vars.remove(" "));
    }

    @Test
    void isolatesUsers() {
        UUID runId = UUID.randomUUID();
        var first = new UserContext(runId, "orders", 1);
        var second = new UserContext(runId, "orders", 2);
        first.vars().local().put("order", String.class, "order-1");
        assertFalse(second.vars().local().get("order", String.class).present());
    }
}
