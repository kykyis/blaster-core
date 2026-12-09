package io.blaster.http.netty.internal.client;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.internal.connection.NioResources;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NettyDnsTest {
    @Test
    void resolvesHostAsynchronouslyAndPreservesItInTheRequest() throws Exception {
        var lookups = new AtomicInteger();
        try (var client = new TransportClient(new NioResources(1), (loop, origin) -> {
            lookups.incrementAndGet();
            assertTrue(loop.inEventLoop());
            return loop.newSucceededFuture(new InetSocketAddress(InetAddress.getLoopbackAddress(), origin.port()));
        }); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var named = URI.create("http://api.blaster.test:" + server.getLocalPort());
            for (var uri : new URI[]{named, Loopback.uri(server, "/")}) {
                var request = HttpRequestSpec.get(uri).build();
                var exchange = client.exchange(request, ExchangeContext.unbounded());
                try (var socket = server.accept()) {
                    socket.setSoTimeout(5000);
                    var wire = Loopback.request(socket);
                    assertTrue(wire.stream()
                            .anyMatch(line -> line.equalsIgnoreCase("Host: " + request.origin().hostHeader())));
                    Loopback.send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
                    assertInstanceOf(ExchangeResult.Success.class,
                            exchange.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
                }
            }
            assertEquals(1, lookups.get());
        }
    }

    @Test
    void classifiesResolverFailure() throws Exception {
        var cause = new UnknownHostException("test failure");
        try (var client = new TransportClient(new NioResources(1), (loop, origin) -> loop.newFailedFuture(cause))) {
            var request = HttpRequestSpec.get(URI.create("http://missing.blaster.test")).build();
            var result = client.exchange(request, ExchangeContext.unbounded()).result().toCompletableFuture().get(5,
                    TimeUnit.SECONDS);
            var failure = assertInstanceOf(ExchangeResult.Failed.class, result).failure();
            assertEquals(TransportFailure.Reason.DNS_FAILED, failure.reason());
            assertEquals(TransportFailure.Phase.DNS, failure.phase());
            assertSame(cause, failure.cause());
        }
    }
}
