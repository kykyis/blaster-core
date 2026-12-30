package io.blaster.http.netty.internal.client;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.AttemptCounter;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

public final class BoundaryProbe {
    private BoundaryProbe() {
    }

    public static void main(String[] args) throws Exception {
        run(false);
        run(true);
    }

    private static void awaitRelease(CountDownLatch entered, CountDownLatch release) {
        entered.countDown();

        try {
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Admission barrier was not released");
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }

    private static void run(boolean cancel) throws Exception {
        var clock = new AtomicLong();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        var attempts = new AttemptCounter(() -> awaitRelease(entered, release));

        try (var client = new TransportClient(new NettyHttpSettings());
                var server = EventLoopProbe.listen()) {
            server.setSoTimeout(5000);

            var request = HttpRequestSpec.get(EventLoopProbe.uri(server, "/boundary")).build();
            var context = new ExchangeContext(Optional.of(Duration.ofSeconds(3)), clock::get, attempts);
            var exchange = client.exchange(request, context);

            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                if (!entered.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("Admission barrier was not entered");
                }

                if (cancel) {
                    exchange.cancel();
                } else {
                    clock.set(Duration.ofSeconds(3).toNanos());
                }
                release.countDown();

                String received = EventLoopProbe.readRequest(socket);
                if (!cancel) {
                    socket.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                }

                var result = exchange.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
                var expected = cancel ? TransportFailure.Reason.CANCELLED : TransportFailure.Reason.TIMEOUT;
                if (!(result instanceof ExchangeResult.Failed failed)
                        || failed.failure().reason() != expected || attempts.count() != 1
                        || !received.equals("GET /boundary HTTP/1.1")) {
                    throw new AssertionError("Unexpected boundary result: " + result + ", " + received);
                }

                System.out.printf("%s attempts=%d server=%s outcome=%s%n", cancel ? "cancel" : "deadline",
                        attempts.count(), received, expected);
            } finally {
                release.countDown();
            }
        }
    }
}
