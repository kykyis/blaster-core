package io.blaster.http.netty;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import io.blaster.http.HttpClient;
import io.blaster.http.HttpClientSettings;
import io.blaster.spi.ClientHandle;
import io.blaster.spi.TransportScope;

final class NettyTransportScope implements TransportScope<HttpClient, HttpClientSettings> {
    private final NioResources resources;
    private final Set<NettyHttpTransport> clients = new LinkedHashSet<>();
    private final CompletableFuture<Void> closeOutcome = new CompletableFuture<>();
    private boolean closing;

    NettyTransportScope(NioResources resources) {
        this.resources = resources;
    }

    @Override
    public ClientHandle<HttpClient> openClient(String name, HttpClientSettings settings) {
        synchronized (clients) {
            if (closing) {
                throw new IllegalStateException("HTTP transport scope is closing");
            }
            var transport = new NettyHttpTransport(resources, null, null, adapt(settings),
                    Thread::startVirtualThread, false);
            var client = new HttpClient(transport).withBaseUrl(settings.baseUrl());
            clients.add(transport);
            return new ClientHandle<>(client, () -> closeClient(transport));
        }
    }

    private void closeClient(NettyHttpTransport client) {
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
        List<NettyHttpTransport> snapshot = null;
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
