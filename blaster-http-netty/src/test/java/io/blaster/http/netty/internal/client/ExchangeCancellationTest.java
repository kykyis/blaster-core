package io.blaster.http.netty.internal.client;

import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpTransport;
import io.blaster.http.netty.internal.connection.NioResources;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.AttemptCounter;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import io.netty.channel.DefaultChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.concurrent.Promise;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ExchangeCancellationTest {
    @Test
    void closesUnfinishedReadsAndPreservesAnAlreadyCompleteResponse() throws Exception {
        try (var transport = new NettyHttpTransport(); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            for (boolean complete : new boolean[]{false, true}) {
                var request = HttpRequestSpec.get(Loopback.uri(server, "/")).header("Connection", "close").build();
                var exchange = transport.exchange(request, ExchangeContext.unbounded());
                try (var socket = server.accept()) {
                    socket.setSoTimeout(5000);
                    Loopback.request(socket);
                    Loopback.send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n" + (complete ? "ab" : "a"));
                    if (complete) {
                        var result = exchange.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
                        assertInstanceOf(ExchangeResult.Success.class, result);
                        exchange.cancel();
                        assertSame(result, exchange.result().toCompletableFuture().join());
                    } else {
                        exchange.cancel();
                        assertCancelled(exchange.result().toCompletableFuture().get(5, TimeUnit.SECONDS),
                                TransportFailure.Phase.READ);
                    }
                    assertEquals(-1, socket.getInputStream().read());
                }
            }
        }
    }

    @Test
    void cancellationDuringDnsStopsBeforeConnect() throws Exception {
        var pendingDns = new CompletableFuture<Promise<InetSocketAddress>>();
        var attempts = new AttemptCounter();
        try (var transport = new TransportClient(new NioResources(1), (loop, origin) -> {
            var answer = loop.<InetSocketAddress>newPromise();
            pendingDns.complete(answer);
            return answer;
        }, (loop, address, handler, timeout) -> fail("Connect must not start"), Duration.ofSeconds(1))) {
            var request = HttpRequestSpec.get(URI.create("http://blocked.test")).build();
            var exchange = transport.exchange(request,
                    new ExchangeContext(Optional.empty(), System::nanoTime, attempts));
            var dns = pendingDns.get(5, TimeUnit.SECONDS);
            exchange.cancel();
            assertCancelled(exchange.result().toCompletableFuture().get(5, TimeUnit.SECONDS),
                    TransportFailure.Phase.DNS);
            assertTrue(dns.isCancelled());
            assertEquals(0, attempts.count());
        }
    }

    @Test
    void closesPendingConnectionsBeforeTheyCanWrite() throws Exception {
        var pending = new CompletableFuture<DefaultChannelPromise>();
        var attempts = new AttemptCounter();
        try (var transport = new TransportClient(new NioResources(1), null, (loop, address, handler, timeout) -> {
            var connect = new DefaultChannelPromise(new EmbeddedChannel(), loop);
            pending.complete(connect);
            return connect;
        }, Duration.ofSeconds(1))) {
            var request = HttpRequestSpec.get(URI.create("http://127.0.0.1")).build();
            var exchange = transport.exchange(request,
                    new ExchangeContext(Optional.empty(), System::nanoTime, attempts));
            var connect = pending.get(5, TimeUnit.SECONDS);
            exchange.cancel();
            assertCancelled(exchange.result().toCompletableFuture().get(5, TimeUnit.SECONDS),
                    TransportFailure.Phase.CONNECT);
            connect.trySuccess();
            assertTrue(connect.channel().closeFuture().await(5, TimeUnit.SECONDS));
            assertEquals(0, attempts.count());
        }
    }

    private static void assertCancelled(ExchangeResult result, TransportFailure.Phase phase) {
        var failed = assertInstanceOf(ExchangeResult.Failed.class, result);
        assertEquals(TransportFailure.Reason.CANCELLED, failed.failure().reason());
        assertEquals(phase, failed.failure().phase());
    }
}
