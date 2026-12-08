package io.blaster.core.internal.scheduling;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ScheduleWindowTest {
    @Test
    void includesTheStartButExcludesTheEndAcrossClockWraparound() {
        var window = new ScheduleWindow(Long.MAX_VALUE - 1, 3);
        assertFalse(window.contains(Long.MAX_VALUE - 2));
        assertTrue(window.contains(Long.MAX_VALUE - 1));
        assertTrue(window.contains(Long.MIN_VALUE));
        assertFalse(window.contains(Long.MIN_VALUE + 1));
    }
}
