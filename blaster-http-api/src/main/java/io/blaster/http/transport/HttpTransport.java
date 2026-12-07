package io.blaster.http.transport;

import io.blaster.http.request.HttpRequestSpec;

/**
 * Asynchronous boundary between the HTTP facade and an adapter.
 * Each accepted exchange must settle once, including when cancelled or closed.
 * Cancellation is idempotent and providers publish results outside their I/O loops.
 */
@FunctionalInterface
public interface HttpTransport {
    ExchangeHandle exchange(HttpRequestSpec request, ExchangeContext context);
}
