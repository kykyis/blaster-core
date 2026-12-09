package io.blaster.http.response;

import java.util.List;

import io.blaster.api.action.ActionOutcome;

import org.junit.jupiter.api.Test;

import static io.blaster.api.action.Action.action;
import static io.blaster.api.action.Chain.chain;
import static io.blaster.http.response.JsonPointer.jsonPointer;
import static org.junit.jupiter.api.Assertions.*;

class JsonPointerTest {
    @Test
    void compilesRootEmptyAndLiteralSegments() {
        assertEquals(List.of(), jsonPointer("").segments());
        assertEquals(List.of(""), jsonPointer("/").segments());
        assertEquals(List.of("item.id"), jsonPointer("/item.id").segments());
        assertEquals(List.of("a/b", "~id"), jsonPointer("/a~1b/~0id").segments());
        assertEquals(List.of("", "~1", ""), jsonPointer("//~01/").segments());
    }

    @Test
    void reportsTheInvalidEscapeAtItsPosition() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> jsonPointer("root")).getMessage()
                .contains("position 0"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> jsonPointer("/a/~2")).getMessage()
                .contains("position 3"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> jsonPointer("/x~")).getMessage()
                .contains("position 2"));
        assertThrows(IllegalArgumentException.class, () -> jsonPointer("#/item"));
    }

    @Test
    void validatesPointersWhenTheDependentFactoryIsInvoked() {
        var chain = chain(action("path", context -> "/~2"))
                .thenWithResult(path -> {
                    var pointer = jsonPointer(path);
                    return action("use-pointer", context -> pointer.expression());
                });

        assertThrows(IllegalArgumentException.class,
                () -> chain.steps().getLast().build(ActionOutcome.success("/~2")));
    }
}
