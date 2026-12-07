package io.blaster.http.netty.internal.transport;

import java.net.InetSocketAddress;

import io.blaster.http.request.Origin;
import io.netty.channel.EventLoop;
import io.netty.util.concurrent.Future;

@FunctionalInterface
interface AddressLookup {
    Future<InetSocketAddress> resolve(EventLoop loop, Origin origin);
}
