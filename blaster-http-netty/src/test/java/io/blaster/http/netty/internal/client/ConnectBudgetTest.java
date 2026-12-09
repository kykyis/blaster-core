package io.blaster.http.netty.internal.client;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import io.blaster.http.netty.internal.connection.NioResources;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ConnectBudgetTest {
    @Test
    void startsTheConnectBudgetOnlyAfterDnsAndClassifiesTimeout() throws Exception {
        var dns = new CompletableFuture<io.netty.util.concurrent.Promise<InetSocketAddress>>();
        var opened = new CompletableFuture<EmbeddedChannel>();
        try (var client = new TransportClient(new NioResources(1), (loop, origin) -> {
            var answer = loop.<InetSocketAddress>newPromise();
            dns.complete(answer);
            return answer;
        }, (loop, address, handler, timeout) -> {
            var channel = new EmbeddedChannel();
            opened.complete(channel);
            return new DefaultChannelPromise(channel, loop);
        }, Duration.ofMillis(100))) {
            var request = HttpRequestSpec.get(URI.create("http://dns.blaster.test")).build();
            var result = client.exchange(request, ExchangeContext.unbounded()).result().toCompletableFuture();
            var pending = dns.get(5, TimeUnit.SECONDS);
            client.nextLoop().schedule(
                    () -> pending.setSuccess(new InetSocketAddress(InetAddress.getLoopbackAddress(), 80)),
                    150, TimeUnit.MILLISECONDS);
            var channel = opened.get(5, TimeUnit.SECONDS);
            var failure = assertInstanceOf(ExchangeResult.Failed.class, result.get(5, TimeUnit.SECONDS)).failure();
            assertEquals(TransportFailure.Reason.CONNECT_TIMEOUT, failure.reason());
            assertEquals(TransportFailure.Phase.CONNECT, failure.phase());
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void distinguishesAConnectFailureFromItsDeadline() throws Exception {
        var cause = new java.net.ConnectException("Test refused");
        try (var client = new TransportClient(new NioResources(1), null, (loop, address, handler, timeout) -> {
            var channel = new EmbeddedChannel();
            ChannelPromise promise = new DefaultChannelPromise(channel, loop);
            promise.setFailure(cause);
            return promise;
        }, Duration.ofSeconds(1))) {
            var request = HttpRequestSpec.get(URI.create("http://127.0.0.1")).build();
            var failure = assertInstanceOf(ExchangeResult.Failed.class,
                    client.exchange(request, ExchangeContext.unbounded()).result().toCompletableFuture().get(5,
                            TimeUnit.SECONDS))
                    .failure();
            assertEquals(TransportFailure.Reason.CONNECT_FAILED, failure.reason());
            assertSame(cause, failure.cause());
        }
    }
}
