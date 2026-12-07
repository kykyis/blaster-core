package io.blaster.http.netty.internal.client;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import io.blaster.http.client.HttpClient;
import io.blaster.http.client.HttpClientSettings;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.TlsTrustStore;
import io.blaster.http.netty.internal.connection.NioResources;
import io.blaster.http.netty.internal.transport.CloseFailures;
import io.blaster.spi.ClientHandle;
import io.blaster.spi.TransportScope;

public final class NettyTransportScope implements TransportScope<HttpClient, HttpClientSettings> {
    private final NioResources resources;
    private final Set<TransportClient> clients = new LinkedHashSet<>();
    private final CompletableFuture<Void> closeOutcome = new CompletableFuture<>();
    private boolean closing;

    public NettyTransportScope() {
        this(new NioResources(1));
    }

    NettyTransportScope(NioResources resources) {
        this.resources = resources;
    }

    @Override
    public ClientHandle<HttpClient> openClient(String name, HttpClientSettings settings) {
        synchronized (clients) {
            if (closing) {
                throw new IllegalStateException("HTTP transport scope is closing");
            }
            var transport = new TransportClient(resources, null, null, adapt(settings),
                    Thread::startVirtualThread, false);
            var client = new HttpClient(transport).withBaseUrl(settings.baseUrl());
            clients.add(transport);
            return new ClientHandle<>(client, () -> closeClient(transport));
        }
    }

    private void closeClient(TransportClient client) {
        if (resources.inEventLoop()) {
            throw new IllegalStateException("Close the HTTP client outside its event loop");
        }
        try {
            client.close();
        } finally {
            synchronized (clients) {
                clients.remove(client);
            }
        }
    }

    @Override
    public void close() {
        if (resources.inEventLoop()) {
            throw new IllegalStateException("Close the HTTP transport outside its event loop");
        }
        List<TransportClient> snapshot = null;
        synchronized (clients) {
            if (!closing) {
                closing = true;
                snapshot = List.copyOf(clients);
            }
        }

        if (snapshot != null) {
            var failures = new CloseFailures();
            snapshot.reversed().forEach(client -> failures.run(() -> closeClient(client)));
            failures.run(resources::close);
            failures.complete(closeOutcome);
        }
        try {
            closeOutcome.join();
        } catch (CompletionException failure) {
            throw (RuntimeException) failure.getCause();
        }
    }

    private static NettyHttpSettings adapt(HttpClientSettings settings) {
        var trust = settings.trustStore();
        return new NettyHttpSettings(settings.connectTimeout(), settings.requestTimeout(),
                settings.maxConnectionsPerOrigin(), settings.maxPendingAcquiresPerOrigin(),
                trust == null ? null : new TlsTrustStore(trust.path(), trust.password()),
                settings.tlsHandshakeTimeout(), settings.maxResponseBodyBytes(), settings.maxOrigins());
    }
}
