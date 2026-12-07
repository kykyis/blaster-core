package io.blaster.http.netty.internal.transport;

import java.net.InetSocketAddress;

import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.EventLoop;

@FunctionalInterface
interface ChannelConnector {
    ChannelFuture connect(EventLoop loop, InetSocketAddress address, ChannelHandler handler, int timeoutMillis);
}
