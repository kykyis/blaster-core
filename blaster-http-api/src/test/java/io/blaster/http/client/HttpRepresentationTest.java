package io.blaster.http.client;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.api.failure.Failure;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;

import org.junit.jupiter.api.Test;

import static io.blaster.http.HttpFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class HttpRepresentationTest {
    record Order(int id) {
    }

    @Test
    void createsDeferredJsonAndDtoActionsWithOriginalMetadata() throws Exception {
        var calls = new AtomicInteger();
        var raw = raw("{\"id\":42}");
        var client = new HttpClient((request, context) -> {
            calls.incrementAndGet();
            return new ExchangeHandle(CompletableFuture.completedFuture(new ExchangeResult.Success(raw)), () -> {
            });
        });
        var request = client.get("http://localhost/orders").named("getOrder").send();
        var json = request.asJson();
        var dto = request.as(Order.class);
        assertEquals(0, calls.get());
        assertEquals("getOrder", json.name());

        var node = json.evaluate(USER).value();
        var mapped = dto.evaluate(USER).value();
        assertEquals(42, node.body().get("id").intValue());
        assertEquals(new Order(42), mapped.body());
        assertSame(raw.headers(), mapped.headers());
        assertEquals(201, node.status());
        assertEquals(2, calls.get());
    }

    @Test
    void classifiesMalformedJsonAndIncompatibleDtosSeparately() throws Exception {
        var malformed = withResponse(raw("{")).get("http://localhost").send().as(Order.class).evaluate(USER);
        assertEquals(Failure.Phase.DECODE_JSON, malformed.failure().phase());
        var invalid = withResponse(raw("{\"id\":\"42\"}")).get("http://localhost").send().as(Order.class)
                .evaluate(USER);
        assertEquals(Failure.Phase.MAP_DTO, invalid.failure().phase());
    }
}
