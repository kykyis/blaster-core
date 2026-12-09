package io.blaster.http.netty.internal.exchange;

import io.blaster.http.netty.internal.connection.NioResources;
import io.blaster.http.transport.AttemptCounter;
import io.blaster.http.transport.TransportFailure.Reason;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WriteAdmissionTest {
    @Test
    void checksTheClockAndCloseStateBeforeCountingTheWrite() {
        try (var resources = new NioResources(1)) {
            var pool = new OriginPool(resources.next(), 1, 0);
            var attempts = new AttemptCounter();
            assertEquals(Reason.TIMEOUT, pool.admitWrite(10, () -> 10, attempts));
            assertEquals(0, attempts.count());

            assertNull(pool.admitWrite(10, () -> 9, attempts));
            pool.stopAdmission();
            assertEquals(Reason.TRANSPORT_CLOSED, pool.admitWrite(10, () -> 9, attempts));
            assertEquals(1, attempts.count());
        }
    }
}
