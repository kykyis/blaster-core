package io.blaster.example.http;

import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import static io.blaster.example.http.OrderServer.Mode.SUCCESS;
import static io.blaster.example.http.OrderServer.Mode.TIMEOUT_RECOVERY;
import static org.junit.jupiter.api.Assertions.*;

class OrderServerTest {
    @Test
    void preservesTheStopFailureAndSuppressesTheCleanupFailure() throws Exception {
        var stopFailure = new IllegalStateException("stop failed");
        var cleanupFailure = new IllegalStateException("cleanup failed");
        var calls = new ArrayList<String>();
        var operations = new OrderServer.Operations() {
            @Override
            public void stop(HttpServer server) {
                calls.add("stop");
                OrderServer.Operations.super.stop(server);
                throw stopFailure;
            }

            @Override
            public void shutdown(ExecutorService executor) {
                calls.add("shutdown");
                OrderServer.Operations.super.shutdown(executor);
                throw cleanupFailure;
            }
        };

        var server = new OrderServer(SUCCESS, true, operations);
        var failure = assertThrows(IllegalStateException.class, server::close);
        server.close();

        assertSame(stopFailure, failure);
        assertArrayEquals(new Throwable[]{cleanupFailure}, failure.getSuppressed());
        assertEquals(List.of("stop", "shutdown"), calls);
        assertTrue(server.executorTerminated());
    }

    @Test
    void avoidsSuppressingTheSameFailure() throws Exception {
        var sharedFailure = new IllegalStateException("shared failure");
        var operations = new OrderServer.Operations() {
            @Override
            public void stop(HttpServer server) {
                OrderServer.Operations.super.stop(server);
                throw sharedFailure;
            }

            @Override
            public void shutdown(ExecutorService executor) {
                OrderServer.Operations.super.shutdown(executor);
                throw sharedFailure;
            }
        };

        var server = new OrderServer(SUCCESS, true, operations);
        var failure = assertThrows(IllegalStateException.class, server::close);
        server.close();

        assertSame(sharedFailure, failure);
        assertEquals(0, failure.getSuppressed().length);
    }

    @Test
    void reportsCleanupFailureWhenStopSucceeds() throws Exception {
        var cleanupFailure = new IllegalStateException("cleanup failed");
        var operations = new OrderServer.Operations() {
            @Override
            public void shutdown(ExecutorService executor) {
                OrderServer.Operations.super.shutdown(executor);
                throw cleanupFailure;
            }
        };

        var server = new OrderServer(SUCCESS, true, operations);
        assertSame(cleanupFailure, assertThrows(IllegalStateException.class, server::close));
        server.close();
    }

    @Test
    void restoresTheInterruptFlagWhenWaitingForTheExecutor() throws Exception {
        var operations = new OrderServer.Operations() {
            @Override
            public void shutdown(ExecutorService executor) {
                var started = new CountDownLatch(1);
                var release = new CompletableFuture<Void>();
                executor.execute(() -> {
                    started.countDown();
                    release.orTimeout(10, TimeUnit.SECONDS).join();
                });

                try {
                    assertTrue(started.await(5, TimeUnit.SECONDS));
                    Thread.currentThread().interrupt();
                    OrderServer.Operations.super.shutdown(executor);
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                } finally {
                    release.complete(null);
                }
            }
        };

        var server = new OrderServer(SUCCESS, true, operations);
        try {
            var failure = assertThrows(IllegalStateException.class, server::close);
            assertInstanceOf(InterruptedException.class, failure.getCause());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
            server.close();
        }
    }

    @Test
    void preservesStartupFailureWhenCleanupFails() {
        var startupFailure = new IllegalStateException("startup failed");
        var cleanupFailure = new IllegalStateException("cleanup failed");
        var operations = new OrderServer.Operations() {
            @Override
            public void start(HttpServer server) {
                OrderServer.Operations.super.start(server);
                throw startupFailure;
            }

            @Override
            public void shutdown(ExecutorService executor) {
                OrderServer.Operations.super.shutdown(executor);
                throw cleanupFailure;
            }
        };

        var failure = assertThrows(IllegalStateException.class, () -> new OrderServer(SUCCESS, true, operations));

        assertSame(startupFailure, failure);
        assertArrayEquals(new Throwable[]{cleanupFailure}, failure.getSuppressed());
    }

    @Test
    void isolatesPortsAndRequestLogsForSimultaneousServers() throws Exception {
        try (var first = new OrderServer(SUCCESS);
                var second = new OrderServer(SUCCESS);
                var create = post(first, "/orders");
                var confirm = post(second, "/orders/demo-order/confirm")) {
            assertNotEquals(first.baseUrl().getPort(), second.baseUrl().getPort());
            assertTrue(response(create).startsWith("HTTP/1.1 201"));
            assertTrue(response(confirm).startsWith("HTTP/1.1 204"));
            assertEquals(List.of(new OrderServer.Request("POST", "/orders")), first.requests());
            assertEquals(List.of(new OrderServer.Request("POST", "/orders/demo-order/confirm")), second.requests());
        }
    }

    @Test
    void closingReleasesTheHeldResponseAndTerminatesTheExecutor() throws Exception {
        var server = new OrderServer(TIMEOUT_RECOVERY);
        try (server; var client = post(server, "/orders")) {
            assertTrue(server.awaitCreate(Duration.ofSeconds(5)));
            assertEquals(List.of(new OrderServer.Request("POST", "/orders")), server.requests());
            server.close();
            assertTrue(server.executorTerminated());
        }
    }

    private static Socket post(OrderServer server, String path) throws Exception {
        var socket = new Socket("127.0.0.1", server.baseUrl().getPort());
        try {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(("POST " + path + " HTTP/1.1\r\nHost: localhost\r\n"
                    + "Content-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            return socket;
        } catch (Exception failure) {
            socket.close();
            throw failure;
        }
    }

    private static String response(Socket socket) throws Exception {
        return new String(socket.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
    }
}
