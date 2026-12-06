package io.blaster.http.netty;

import java.time.Duration;

import io.blaster.http.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.HttpTransport;
import io.netty.channel.EventLoop;

public final class NettyHttpTransport implements HttpTransport, AutoCloseable {
    private final NioResources resources;
    private final AddressLookup lookup;
    private final ChannelConnector connector;
    private final Duration connectTimeout;

    public NettyHttpTransport() {
        this(new NioResources(1), null);
    }

    NettyHttpTransport(NioResources resources, AddressLookup lookup) {
        this(resources, lookup, resources::connect, Duration.ofSeconds(1));
    }

    NettyHttpTransport(NioResources resources, AddressLookup lookup, ChannelConnector connector, Duration connectTimeout) {
        this.resources = resources;
        this.connector = connector;
        this.connectTimeout = connectTimeout;
        this.lookup = lookup == null ? resources::resolve : lookup;
    }

    EventLoop nextLoop() {
        return resources.next();
    }

    @Override
    public ExchangeHandle exchange(HttpRequestSpec request, ExchangeContext context) {
        var operation = new HttpExchange(nextLoop(), request, context, lookup, connector, connectTimeout);
        operation.start();
        return operation.handle();
    }

    @Override
    public void close() {
        resources.close();
    }
}
