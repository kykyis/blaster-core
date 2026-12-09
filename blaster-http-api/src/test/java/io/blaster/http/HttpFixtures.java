package io.blaster.http;

import java.net.http.HttpHeaders;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import io.blaster.api.context.UserContext;
import io.blaster.http.client.HttpClient;
import io.blaster.http.response.RawResponse;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;

public final class HttpFixtures {
    private HttpFixtures() {
    }

    public static final UserContext USER = new UserContext(UUID.randomUUID(), "orders", 1);

    public static HttpClient withResponse(RawResponse raw) {
        return new HttpClient((request, context) -> new ExchangeHandle(
                CompletableFuture.completedFuture(new ExchangeResult.Success(raw)), () -> {
                }));
    }

    public static RawResponse raw(String body) {
        return raw(body.getBytes(StandardCharsets.UTF_8), Map.of());
    }

    public static RawResponse raw(byte[] body, Map<String, List<String>> headers) {
        return RawResponse.copyOf(201, HttpHeaders.of(headers, (name, value) -> true), ByteBuffer.wrap(body));
    }
}
