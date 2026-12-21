package io.blaster.example.http;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

final class OrderServer implements AutoCloseable {
    static final int WORKERS = 4;
    static final String DEMO_ORDER = "demo-order";
    static final String FALLBACK_ORDER = "fallback-order";

    enum Mode {
        SUCCESS, MISSING_FIELD, TIMEOUT_RECOVERY
    }

    record Request(String method, String path) {
    }

    interface Operations {
        default void start(HttpServer server) {
            server.start();
        }

        default void stop(HttpServer server) {
            server.stop(0);
        }

        default void shutdown(ExecutorService executor) {
            executor.shutdownNow();
            try {
                if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Order server executor did not terminate");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while closing the order server", interrupted);
            }
        }
    }

    private static final Operations DEFAULT_OPERATIONS = new Operations() {
    };

    private final HttpServer server;
    private final ExecutorService executor;
    private final Operations operations;
    private final Mode mode;
    private final boolean journalEnabled;
    private final List<Request> requests = new ArrayList<>();
    private final CountDownLatch createReceived = new CountDownLatch(1);
    private final CountDownLatch releaseCreate = new CountDownLatch(1);
    private final AtomicBoolean closed = new AtomicBoolean();

    OrderServer(Mode mode) throws IOException {
        this(mode, true);
    }

    OrderServer(Mode mode, boolean journalEnabled) throws IOException {
        this(mode, journalEnabled, DEFAULT_OPERATIONS);
    }

    OrderServer(Mode mode, boolean journalEnabled, Operations operations) throws IOException {
        this.mode = mode;
        this.journalEnabled = journalEnabled;
        this.operations = operations;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newFixedThreadPool(WORKERS, Thread.ofPlatform().name("order-server-", 1).factory());
        try {
            server.setExecutor(executor);
            server.createContext("/orders", this::handle);
            operations.start(server);
        } catch (RuntimeException | Error failure) {
            runCleanup(failure, this::close);
            throw failure;
        }
    }

    URI baseUrl() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    List<Request> requests() {
        synchronized (requests) {
            return List.copyOf(requests);
        }
    }

    boolean awaitCreate(Duration timeout) throws InterruptedException {
        return createReceived.await(timeout.toNanos(), TimeUnit.NANOSECONDS);
    }

    void releaseCreate() {
        releaseCreate.countDown();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var request = new Request(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath());
            exchange.getRequestBody().transferTo(OutputStream.nullOutputStream());

            if (journalEnabled) {
                synchronized (requests) {
                    requests.add(request);
                }
            }

            if (!request.method().equals("POST")) {
                exchange.sendResponseHeaders(405, -1);
            } else if (request.path().equals("/orders")) {
                create(exchange);
            } else if (request.path()
                    .equals(confirmationPath(mode == Mode.TIMEOUT_RECOVERY ? FALLBACK_ORDER : DEMO_ORDER))) {
                exchange.sendResponseHeaders(204, -1);
            } else {
                exchange.sendResponseHeaders(404, -1);
            }
        }
    }

    private void create(HttpExchange exchange) throws IOException {
        createReceived.countDown();

        if (mode == Mode.TIMEOUT_RECOVERY) {
            try {
                releaseCreate.await();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            }
        }

        if (!closed.get()) {
            String json = mode == Mode.MISSING_FIELD ? "{}" : "{\"orderId\":\"" + DEMO_ORDER + "\"}";
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(201, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    static String confirmationPath(String orderId) {
        return "/orders/" + orderId + "/confirm";
    }

    boolean executorTerminated() {
        return executor.isTerminated();
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            releaseCreate();

            try {
                operations.stop(server);
            } catch (RuntimeException | Error failure) {
                runCleanup(failure, () -> operations.shutdown(executor));
                throw failure;
            }

            operations.shutdown(executor);
        }
    }

    private static void runCleanup(Throwable primaryFailure, Runnable cleanup) {
        try {
            cleanup.run();
        } catch (RuntimeException | Error cleanupFailure) {
            if (primaryFailure != cleanupFailure) {
                primaryFailure.addSuppressed(cleanupFailure);
            }
        }
    }
}
