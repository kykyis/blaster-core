package io.blaster.http.netty;

import io.blaster.http.client.HttpClient;
import io.blaster.http.client.HttpClientSettings;
import io.blaster.http.netty.internal.transport.NettyTransportScope;
import io.blaster.spi.ProtocolProvider;
import io.blaster.spi.TransportScope;

public final class NettyHttpProvider implements ProtocolProvider<HttpClient, HttpClientSettings> {
    @Override
    public String id() {
        return "http";
    }

    @Override
    public Class<HttpClient> clientType() {
        return HttpClient.class;
    }

    @Override
    public Class<HttpClientSettings> settingsType() {
        return HttpClientSettings.class;
    }

    @Override
    public TransportScope<HttpClient, HttpClientSettings> openTransport() {
        return new NettyTransportScope();
    }
}
