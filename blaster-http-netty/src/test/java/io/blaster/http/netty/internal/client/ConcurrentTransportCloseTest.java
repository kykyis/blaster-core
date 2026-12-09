package io.blaster.http.netty.internal.client;

import java.net.URI;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.internal.connection.NioResources;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.ReferenceCountUtil;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ConcurrentTransportCloseTest {
    @Test
    void bothClosersWaitForAnAcceptedExchangeAndTheEventLoop() throws Exception {
        try (var transport = new TransportClient(new NettyHttpSettings()); var server = Loopback.listen()) {
            server.setSoTimeout(5000);
            var active = transport.exchange(HttpRequestSpec.get(Loopback.uri(server, "/")).build(),
                    ExchangeContext.unbounded());
            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                Loopback.request(socket);
                var blocked = new CountDownLatch(1);
                var release = new CountDownLatch(1);
                var starting = new CountDownLatch(2);
                var failed = new AtomicReference<Throwable>();
                transport.nextLoop().execute(() -> {
                    blocked.countDown();
                    await(release);
                });
                await(blocked);
                Runnable close = () -> {
                    starting.countDown();
                    try {
                        transport.close();
                    } catch (RuntimeException failure) {
                        failed.compareAndSet(null, failure);
                    }
                };
                var first = Thread.ofVirtual().start(close);
                var second = Thread.ofVirtual().start(close);
                try {
                    await(starting);
                    assertFalse(first.join(Duration.ofMillis(30)));
                    assertFalse(second.join(Duration.ofMillis(30)));
                    assertFalse(active.result().toCompletableFuture().isDone());
                } finally {
                    release.countDown();
                }
                assertTrue(first.join(Duration.ofSeconds(5)));
                assertTrue(second.join(Duration.ofSeconds(5)));
                assertNull(failed.get());
                assertInstanceOf(ExchangeResult.Failed.class, active.result().toCompletableFuture().join());
            }
        }
    }

    @Test
    void aFailedPoolDoesNotPreventOtherPoolsAndTheGroupFromClosing() throws Exception {
        var resources = new NioResources(1);
        var good = new AtomicInteger();
        var brokenChannel = new AtomicReference<EmbeddedChannel>();
        var cause = new IllegalStateException("Test pool close failure");
        var transport = new TransportClient(resources, null, (loop, address, handler, timeout) -> {
            boolean broken = address.getPort() == 8081;
            var channel = new EmbeddedChannel(new ChannelOutboundHandlerAdapter() {
                @Override
                public void close(ChannelHandlerContext context, ChannelPromise promise) {
                    if (broken) {
                        promise.setFailure(cause);
                    } else {
                        good.incrementAndGet();
                        context.close(promise);
                    }
                }

                @Override
                public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
                    ReferenceCountUtil.release(message);
                    promise.setSuccess();
                    loop.execute(() -> {
                        var response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
                        response.headers().setInt("Content-Length", 0);
                        context.pipeline().fireChannelRead(response);
                    });
                }
            });
            if (broken) {
                brokenChannel.set(channel);
            }
            return new DefaultChannelPromise(channel, loop).setSuccess();
        }, Duration.ofSeconds(1));
        try {
            for (int port : new int[]{8081, 8082}) {
                var request = HttpRequestSpec.get(URI.create("http://127.0.0.1:" + port)).build();
                assertInstanceOf(ExchangeResult.Success.class, transport.exchange(request, ExchangeContext.unbounded())
                        .result().toCompletableFuture().get(5, TimeUnit.SECONDS));
            }
            var failure = assertThrows(IllegalStateException.class, transport::close);
            assertSame(failure, assertThrows(IllegalStateException.class, transport::close));
            assertEquals(1, good.get());
            assertTrue(resources.terminated());
        } finally {
            var channel = brokenChannel.get();
            if (channel != null) {
                channel.pipeline().remove(ChannelOutboundHandlerAdapter.class);
                channel.finishAndReleaseAll();
            }
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }
}
