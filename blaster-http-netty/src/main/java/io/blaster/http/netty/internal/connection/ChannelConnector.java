package io.blaster.http.netty.internal.connection;

import java.net.InetSocketAddress;

import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.EventLoop;

@FunctionalInterface
public interface ChannelConnector {
    public ChannelFuture connect(EventLoop loop, InetSocketAddress address, ChannelHandler handler, int timeoutMillis);
}
