package io.blaster.http.netty;

import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.netty.internal.transport.TransportClient;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.HttpTransport;

public final class NettyHttpTransport implements HttpTransport, AutoCloseable {
    private final TransportClient client;

    public NettyHttpTransport() {
        this(new NettyHttpSettings());
    }

    public NettyHttpTransport(NettyHttpSettings settings) {
        this.client = new TransportClient(settings);
    }

    @Override
    public ExchangeHandle exchange(HttpRequestSpec request, ExchangeContext context) {
        return client.exchange(request, context);
    }

    @Override
    public void close() {
        client.close();
    }
}
