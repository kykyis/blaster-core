package io.blaster.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JavaVersionTest {
    @Test
    void runsOnJava25() {
        Runtime.Version version = Runtime.version();
        System.out.println("Test JVM: " + version);
        assertEquals(25, version.feature());
    }
}
