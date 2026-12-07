package io.blaster.http.netty.internal.client;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;

import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.internal.connection.AddressLookup;
import io.blaster.http.netty.internal.connection.ChannelConnector;
import io.blaster.http.netty.internal.connection.NioResources;
import io.blaster.http.netty.internal.connection.TlsContexts;
import io.blaster.http.netty.internal.transport.CloseFailures;
import io.blaster.http.netty.internal.transport.HttpExchange;
import io.blaster.http.netty.internal.transport.OriginPool;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.request.Origin;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.HttpTransport;
import io.blaster.http.transport.TransportFailure;
import io.netty.channel.EventLoop;
import io.netty.handler.ssl.SslContext;

public final class TransportClient implements HttpTransport, AutoCloseable {
    private final NioResources resources;
    private final boolean ownsResources;
    private final AddressLookup lookup;
    private final ChannelConnector connector;
    private final NettyHttpSettings settings;
    private final SslContext tls;
    private final Executor publisher;
    private final Set<HttpExchange> active = new HashSet<>();
    private final Map<Origin, OriginPool> pools = new HashMap<>();
    private final CompletableFuture<Void> closeOutcome = new CompletableFuture<>();
    private boolean closed;

    public TransportClient(NettyHttpSettings settings) {
        this(new NioResources(1), null, null, settings);
    }

    TransportClient(NioResources resources, AddressLookup lookup) {
        this(resources, lookup, resources::connect, Duration.ofSeconds(1));
    }

    TransportClient(NioResources resources, AddressLookup lookup, ChannelConnector connector, Duration connectTimeout) {
        this(resources, lookup, connector, new NettyHttpSettings(connectTimeout, Duration.ofSeconds(5), 4, 64));
    }

    TransportClient(NioResources resources, AddressLookup lookup, ChannelConnector connector,
                       NettyHttpSettings settings) {
        this(resources, lookup, connector, settings, Thread::startVirtualThread);
    }

    TransportClient(NioResources resources, AddressLookup lookup, ChannelConnector connector,
                       NettyHttpSettings settings, Executor publisher) {
        this(resources, lookup, connector, settings, publisher, true);
    }

    TransportClient(NioResources resources, AddressLookup lookup, ChannelConnector connector,
                       NettyHttpSettings settings, Executor publisher, boolean ownsResources) {
        this.resources = resources;
        this.ownsResources = ownsResources;
        this.publisher = publisher;
        this.settings = Objects.requireNonNull(settings, "settings");
        try {
            this.tls = TlsContexts.create(settings.trustStore());
        } catch (RuntimeException cause) {
            if (ownsResources) {
                try {
                    resources.close();
                } catch (RuntimeException closeFailure) {
                    if (cause != closeFailure) {
                        cause.addSuppressed(closeFailure);
                    }
                }
            }
            throw cause;
        }
        this.connector = connector == null ? resources::connect : connector;
        this.lookup = lookup == null ? resources::resolve : lookup;
    }

    EventLoop nextLoop() {
        return resources.next();
    }

    @Override
    public ExchangeHandle exchange(HttpRequestSpec request, ExchangeContext context) {
        HttpExchange operation;
        synchronized (active) {
            if (closed) {
                return rejected(TransportFailure.Reason.TRANSPORT_CLOSED);
            }
            var origin = request.origin();
            var pool = pools.get(origin);
            if (pool == null) {
                if (pools.size() >= settings.maxOrigins()) {
                    return rejected(TransportFailure.Reason.ORIGIN_LIMIT_REACHED);
                }
                pool = new OriginPool(nextLoop(), settings.maxConnectionsPerOrigin(), settings.maxPendingPerOrigin());
                pools.put(origin, pool);
            }
            operation = new HttpExchange(pool, request, context, lookup, connector, settings, tls, publisher, this::retire);
            active.add(operation);
        }
        return operation.start();
    }

    private static ExchangeHandle rejected(TransportFailure.Reason reason) {
        var failure = new TransportFailure(reason, TransportFailure.Phase.ACQUIRE, null);
        return new ExchangeHandle(CompletableFuture.completedFuture(new ExchangeResult.Failed(failure)), () -> {});
    }

    private void retire(HttpExchange operation) {
        synchronized (active) {
            active.remove(operation);
        }
    }

    @Override
    public void close() {
        if (resources.inEventLoop()) {
            throw new IllegalStateException("Close the HTTP transport outside its event loop");
        }
        List<HttpExchange> snapshot = null;
        List<OriginPool> poolSnapshot = List.of();
        synchronized (active) {
            if (!closed) {
                closed = true;
                snapshot = List.copyOf(active);
                poolSnapshot = List.copyOf(pools.values());
                pools.clear();
                poolSnapshot.forEach(OriginPool::stopAdmission);
            }
        }
        if (snapshot != null) {
            var failures = new CloseFailures();
            snapshot.forEach(operation -> failures.run(operation::shutdown));
            var poolsClosing = new ArrayList<CompletableFuture<Void>>();
            for (var pool : poolSnapshot) {
                failures.run(() -> poolsClosing.add(pool.close()));
            }
            try {
                failures.run(() -> failures.await(poolsClosing));
            } finally {
                if (ownsResources) {
                    failures.run(resources::close);
                }
                failures.awaitPublications(snapshot);
                failures.complete(closeOutcome);
            }
        }
        try {
            closeOutcome.join();
        } catch (CompletionException cause) {
            throw (RuntimeException) cause.getCause();
        }
    }
}
