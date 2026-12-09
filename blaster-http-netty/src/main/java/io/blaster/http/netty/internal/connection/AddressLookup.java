package io.blaster.http.netty.internal.connection;

import java.net.InetSocketAddress;

import io.blaster.http.request.Origin;

import io.netty.channel.EventLoop;
import io.netty.util.concurrent.Future;

@FunctionalInterface
public interface AddressLookup {
    public Future<InetSocketAddress> resolve(EventLoop loop, Origin origin);
}
