package io.blaster.http.netty.internal.client;

import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.blaster.http.netty.internal.connection.NioResources;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.AttemptCounter;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HttpExchangeStateTest {
    @Test
    void recordsOneAttemptAtTheWriteBoundaryAndKeepsTheFirstFailure() throws Exception {
        var notifications = new AtomicInteger();
        var attempts = new AttemptCounter(notifications::incrementAndGet);
        var cause = new java.io.IOException("Test write failure");
        try (var client = new TransportClient(new NioResources(1), null, (loop, address, handler, timeout) -> {
            var channel = new EmbeddedChannel(new ChannelOutboundHandlerAdapter() {
                @Override
                public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
                    assertTrue(loop.inEventLoop());
                    assertEquals(1, attempts.count());
                    assertEquals(1, notifications.get());
                    ReferenceCountUtil.release(message);
                    promise.setFailure(cause);
                }
            });
            return new DefaultChannelPromise(channel, loop).setSuccess();
        }, Duration.ofSeconds(1))) {
            var request = HttpRequestSpec.get(URI.create("http://127.0.0.1")).build();
            var context = new ExchangeContext(Optional.empty(), System::nanoTime, attempts);
            var exchange = client.exchange(request, context);
            var failed = assertInstanceOf(ExchangeResult.Failed.class,
                    exchange.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
            exchange.cancel();
            assertEquals(TransportFailure.Reason.WRITE_FAILED, failed.failure().reason());
            assertSame(cause, failed.failure().cause());
            assertSame(failed, exchange.result().toCompletableFuture().join());
            assertEquals(1, attempts.count());
            assertEquals(1, notifications.get());
        }
    }
}
