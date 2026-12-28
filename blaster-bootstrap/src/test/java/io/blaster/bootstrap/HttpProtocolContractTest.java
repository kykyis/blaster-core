package io.blaster.bootstrap;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import io.blaster.api.action.ActionOutcome;
import io.blaster.api.context.UserContext;
import io.blaster.http.client.HttpClient;
import io.blaster.http.client.HttpClientSettings;
import io.blaster.http.netty.NettyHttpProvider;
import io.blaster.http.netty.NettyHttpTransport;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.spi.ClientHandle;
import io.blaster.spi.ProtocolProvider;
import io.blaster.spi.TransportScope;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import static org.junit.jupiter.api.Assertions.*;

class HttpProtocolContractTest extends ProtocolContract {
    @Override
    Fixture createFixture() throws Exception {
        return new HttpFixture();
    }

    private static final class HttpFixture implements Fixture {
        private final NettyHttpProvider provider = new NettyHttpProvider();
        private final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        private final ConcurrentHashMap<String, Gate> gates = new ConcurrentHashMap<>();
        private final TransportScope<HttpClient, HttpClientSettings> transport = provider
                .openTransport();
        private final AtomicLong clock = new AtomicLong();
        private final AtomicInteger clients = new AtomicInteger();
        private final HttpClientSettings settings;

        HttpFixture() throws Exception {
            server.setExecutor(executor);
            server.createContext("/", this::handle);
            server.start();
            settings = new HttpClientSettings(URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
        }

        private void handle(HttpExchange exchange) throws IOException {
            var gate = gates.get(exchange.getRequestURI().getPath());
            try (exchange) {
                if (gate == null) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }

                gate.enter();
                exchange.sendResponseHeaders(204, -1);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                if (gate != null) {
                    gate.delivered.countDown();
                }
            }
        }

        @Override
        public void awaitDelivery(Gate gate) throws InterruptedException {
            assertTrue(gate.delivered.await(5, TimeUnit.SECONDS));
        }

        public ProtocolProvider<?, ?> provider() {
            return provider;
        }

        public Object settings() {
            return settings;
        }

        public Client open(String name) throws Exception {
            return track(transport.openClient(name, settings));
        }

        @Override
        public Client timedClient() {
            // The public transport accepts a clock per exchange. Advance it only after loopback receipt.
            var timed = new NettyHttpTransport();
            var client = new HttpClient((request, context) -> timed.exchange(request,
                    new ExchangeContext(context.remainingBudget(), clock::get, context.attempts())));
            return track(new ClientHandle<>(client.withBaseUrl(settings.baseUrl()), timed));
        }

        @Override
        public void deliverTimeout(Gate gate) {
            clock.set(Duration.ofSeconds(30).toNanos());
            gate.complete();
        }

        private Client track(ClientHandle<HttpClient> handle) {
            clients.incrementAndGet();
            return new Client() {
                public Result execute(Gate gate, Duration budget) throws Exception {
                    var path = "/" + UUID.randomUUID();
                    gates.put(path, gate);
                    try {
                        var context = new UserContext(UUID.randomUUID(), "contract", 1, resource -> {
                            throw new IllegalStateException("No resources");
                        }, () -> Optional.ofNullable(budget));
                        var outcome = handle.client().get(path).named("probe").send().asText().evaluate(context);
                        if (outcome.status() == ActionOutcome.Status.SUCCESS) {
                            return Result.SUCCESS;
                        }

                        return switch (outcome.failure().reason()) {
                            case "TIMEOUT" -> Result.TIMED_OUT;
                            case "CANCELLED" -> Result.CANCELLED;
                            case "TRANSPORT_CLOSED" -> Result.CLOSED;
                            default -> throw new AssertionError(outcome.failure());
                        };
                    } catch (InterruptedException cancelled) {
                        Thread.interrupted();
                        return Result.CANCELLED;
                    } finally {
                        gates.remove(path);
                    }
                }

                public void close() throws Exception {
                    handle.close();
                    clients.decrementAndGet();
                }
            };
        }

        public void closeTransport() throws Exception {
            transport.close();
        }

        public void close() throws Exception {
            try {
                assertEquals(0, clients.get());
                closeTransport();
            } finally {
                server.stop(0);
                executor.close();
            }
        }
    }
}
