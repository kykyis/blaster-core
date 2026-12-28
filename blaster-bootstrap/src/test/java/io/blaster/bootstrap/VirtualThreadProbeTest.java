package io.blaster.bootstrap;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VirtualThreadProbeTest {
    @Test
    void separatesCancellationFromReleaseAndClosesEveryOwner() throws InterruptedException {
        for (int owners = 1; owners <= 2; owners++) {
            for (var client : VirtualThreadProbe.Client.values()) {
                var normal = VirtualThreadProbe.run(client, owners, false);
                verifyClosed(normal);
                assertEquals(owners, normal.heldBeforeRelease());
                assertEquals(-1, normal.signal());
                assertEquals(-1, normal.observed());
                assertTrue(normal.start() <= normal.release());
                assertTrue(normal.release() <= normal.exit());

                var sample = VirtualThreadProbe.run(client, owners, true);
                verifyClosed(sample);
                assertTrue(sample.start() <= sample.signal());
                assertTrue(sample.signal() <= sample.observed());
                assertTrue(sample.observed() <= sample.exit());
                assertTrue(sample.observed() <= sample.release());
                if (client == VirtualThreadProbe.Client.IMMEDIATE) {
                    assertEquals(owners - 1, sample.heldBeforeRelease());
                    assertTrue(sample.close() <= sample.release());
                } else {
                    assertEquals(owners, sample.heldBeforeRelease());
                    assertTrue(sample.release() <= sample.exit());
                }
            }
        }
    }

    private static void verifyClosed(VirtualThreadProbe.Sample sample) {
        assertEquals(sample.owners(), sample.entered());
        assertEquals(sample.owners(), sample.exited());
        assertEquals(sample.owners(), sample.closed());
        assertEquals(0, sample.remaining());
        assertTrue(sample.exit() <= sample.close());
    }
}
