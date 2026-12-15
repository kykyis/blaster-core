package io.blaster.http.netty.internal.connection;

import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

import io.blaster.http.netty.internal.shutdown.CloseFailures;
import io.blaster.http.request.Origin;

import io.netty.bootstrap.Bootstrap;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoop;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.resolver.dns.DnsAddressResolverGroup;
import io.netty.resolver.dns.DnsNameResolverBuilder;
import io.netty.util.concurrent.Future;

public final class NioResources implements AutoCloseable {
    private final MultiThreadIoEventLoopGroup group;
    private final DnsAddressResolverGroup resolver = new DnsAddressResolverGroup(new DnsNameResolverBuilder()
            .datagramChannelType(NioDatagramChannel.class).socketChannelType(NioSocketChannel.class));

    public NioResources(int threads) {
        group = new MultiThreadIoEventLoopGroup(threads, NioIoHandler.newFactory());
    }

    public EventLoop next() {
        return group.next();
    }

    ChannelFuture connect(EventLoop loop, InetSocketAddress address, ChannelHandler handler) {
        return connect(loop, address, handler, 1000);
    }

    public ChannelFuture connect(EventLoop loop, InetSocketAddress address, ChannelHandler handler, int timeoutMillis) {
        return new Bootstrap()
                .group(loop)
                .channel(NioSocketChannel.class)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, timeoutMillis)
                .handler(handler)
                .connect(address);
    }

    public Future<InetSocketAddress> resolve(EventLoop loop, Origin origin) {
        return resolver.getResolver(loop).resolve(InetSocketAddress.createUnresolved(origin.host(), origin.port()));
    }

    public boolean inEventLoop() {
        for (var executor : group) {
            if (executor.inEventLoop()) {
                return true;
            }
        }
        return false;
    }

    public boolean terminated() {
        return group.isTerminated();
    }

    @Override
    public void close() {
        var failures = new CloseFailures();
        failures.run(resolver::close);
        failures.run(this::shutdownGroup);
        failures.throwIfAny();
    }

    private void shutdownGroup() {
        awaitTermination(group.shutdownGracefully(0, 5, TimeUnit.SECONDS));
    }

    static void awaitTermination(Future<?> termination) {
        if (!termination.awaitUninterruptibly(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("HTTP event loop shutdown timed out");
        }

        if (!termination.isSuccess()) {
            throw new IllegalStateException("HTTP event loop shutdown failed", termination.cause());
        }
    }
}
