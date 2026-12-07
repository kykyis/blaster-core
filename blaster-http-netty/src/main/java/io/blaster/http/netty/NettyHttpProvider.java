package io.blaster.http.netty;

import io.blaster.http.HttpClient;
import io.blaster.http.HttpClientSettings;
import io.blaster.spi.ClientHandle;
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
        var resources = new NioResources(1);
        return new TransportScope<>() {
            @Override
            public ClientHandle<HttpClient> openClient(String name, HttpClientSettings settings) {
                var client = new NettyHttpTransport(resources, null, null, adapt(settings),
                        Thread::startVirtualThread, false);
                return new ClientHandle<>(new HttpClient(client).withBaseUrl(settings.baseUrl()), client);
            }

            @Override
            public void close() {
                resources.close();
            }
        };
    }

    private static NettyHttpSettings adapt(HttpClientSettings settings) {
        var trust = settings.trustStore();
        return new NettyHttpSettings(settings.connectTimeout(), settings.requestTimeout(),
                settings.maxConnectionsPerOrigin(), settings.maxPendingAcquiresPerOrigin(),
                trust == null ? null : new TlsTrustStore(trust.path(), trust.password()),
                settings.tlsHandshakeTimeout(), settings.maxResponseBodyBytes(), settings.maxOrigins());
    }
}
