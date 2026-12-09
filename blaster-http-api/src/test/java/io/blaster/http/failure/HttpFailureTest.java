package io.blaster.http.failure;

import java.util.concurrent.CompletableFuture;

import io.blaster.api.failure.Failure;
import io.blaster.http.client.HttpClient;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import org.junit.jupiter.api.Test;

import static io.blaster.http.HttpFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class HttpFailureTest {
    @Test
    void exposesOriginalBytesOnDecodeFailureAndNoResponseOnTransportFailure() throws Exception {
        var raw = raw("{");
        var decode = withResponse(raw).get("http://localhost").send().asJson().evaluate(USER);
        var diagnostic = new HttpFailure(decode.failure());
        assertEquals("INVALID_JSON", diagnostic.reason());
        assertEquals(Failure.Phase.DECODE_JSON, diagnostic.phase());
        assertSame(raw, diagnostic.rawResponse());
        assertEquals(201, diagnostic.rawResponse().status());
        assertArrayEquals(new byte[]{'{'}, diagnostic.rawResponse().bodyBytes());

        var timeout = new TransportFailure(TransportFailure.Reason.TIMEOUT, TransportFailure.Phase.READ, null);
        var client = new HttpClient((spec, context) -> new ExchangeHandle(
                CompletableFuture.completedFuture(new ExchangeResult.Failed(timeout)), () -> {
                }));
        var transport = new HttpFailure(client.get("http://localhost").send().asJson().evaluate(USER).failure());
        assertNull(transport.rawResponse());
        assertSame(timeout, transport.transportFailure());
    }
}
