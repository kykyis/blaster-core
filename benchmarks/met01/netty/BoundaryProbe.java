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
    private static final Duration BUDGET = Duration.ofSeconds(3);

    private BoundaryProbe() {
    }

    public static void main(String[] args) throws Exception {
        long deadline = BUDGET.toNanos();
        run("before", deadline - 1, false);
        run("at", deadline, false);
        run("after", deadline + 1, false);
        run("cancel", 0, true);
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

    private static void run(String label, long now, boolean cancel) throws Exception {
        var clock = new AtomicLong();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        var attempts = new AttemptCounter(() -> awaitRelease(entered, release));

        try (var client = new TransportClient(new NettyHttpSettings());
                var server = EventLoopProbe.listen()) {
            server.setSoTimeout(5000);

            var request = HttpRequestSpec.get(EventLoopProbe.uri(server, "/boundary")).build();
            var context = new ExchangeContext(Optional.of(BUDGET), clock::get, attempts);
            var exchange = client.exchange(request, context);

            try (var socket = server.accept()) {
                socket.setSoTimeout(5000);
                if (!entered.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("Admission barrier was not entered");
                }

                if (cancel) {
                    exchange.cancel();
                } else {
                    clock.set(now);
                }
                release.countDown();

                String received = EventLoopProbe.readRequest(socket);
                if (!cancel) {
                    socket.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                }

                var result = exchange.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
                if (attempts.count() != 1 || !received.equals("GET /boundary HTTP/1.1")) {
                    throw new AssertionError("Unexpected attempt count or server request: " + received);
                }

                String outcome = verifyOutcome(result, now, cancel);
                System.out.printf("%s clockNs=%d attempts=%d server=%s outcome=%s%n", label, now,
                        attempts.count(), received, outcome);
            } finally {
                release.countDown();
            }
        }
    }

    private static String verifyOutcome(ExchangeResult result, long now, boolean cancel) {
        if (!cancel && now < BUDGET.toNanos()) {
            if (!(result instanceof ExchangeResult.Success)) {
                throw new AssertionError("Expected success before deadline: " + result);
            }
            return "SUCCESS";
        }

        var expected = cancel ? TransportFailure.Reason.CANCELLED : TransportFailure.Reason.TIMEOUT;
        if (!(result instanceof ExchangeResult.Failed failed) || failed.failure().reason() != expected) {
            throw new AssertionError("Unexpected boundary result: " + result);
        }
        return expected.name();
    }
}
