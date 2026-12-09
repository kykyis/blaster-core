package io.blaster.http.netty.internal.client;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpTransport;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ExchangeCompletionTest {
    @Test
    void publicCompletionCopiesCannotAlterTheAdapterResult() throws Exception {
        try (var transport = new NettyHttpTransport(); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var request = HttpRequestSpec.get(Loopback.uri(server, "/")).build();
            var exchange = transport.exchange(request, ExchangeContext.unbounded());
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                Loopback.request(socket);
                assertTrue(exchange.result().toCompletableFuture().cancel(false));
                assertTrue(exchange.result().toCompletableFuture().complete(null));
                assertFalse(exchange.result().toCompletableFuture().isDone());
                OriginPoolLimitTest.respond(socket);
                assertInstanceOf(ExchangeResult.Success.class,
                        exchange.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void aBlockingSubscriberDoesNotBlockAnotherExchangeAndCanCloseTheTransport() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var transport = new NettyHttpTransport(); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var request = HttpRequestSpec.get(Loopback.uri(server, "/")).build();
            var exchange = transport.exchange(request, ExchangeContext.unbounded());
            var subscriber = exchange.result().thenRun(() -> {
                entered.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(exception);
                }
                transport.close();
            });
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                Loopback.request(socket);
                OriginPoolLimitTest.respond(socket);
                try {
                    assertTrue(entered.await(5, TimeUnit.SECONDS));
                    var second = transport.exchange(request, ExchangeContext.unbounded());
                    Loopback.request(socket);
                    OriginPoolLimitTest.respond(socket);
                    assertInstanceOf(ExchangeResult.Success.class,
                            second.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
                } finally {
                    release.countDown();
                }
                subscriber.toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
        }
    }
}
