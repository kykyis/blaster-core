package io.blaster.http.transport;

import io.blaster.http.HttpRequestSpec;

/** Asynchronous boundary between the HTTP facade and an adapter. */
@FunctionalInterface
public interface HttpTransport {
    ExchangeHandle exchange(HttpRequestSpec request, ExchangeContext context);
}
