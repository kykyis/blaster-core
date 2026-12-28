package io.blaster.http.netty.internal.client;

import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import io.blaster.api.action.ActionOutcome;
import io.blaster.api.context.UserContext;
import io.blaster.http.client.HttpClient;
import io.blaster.http.netty.Loopback;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.internal.connection.NioResources;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

import io.netty.channel.ChannelFuture;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HttpVirtualThreadCancellationTest {
    private static final Duration LIMIT = Duration.ofSeconds(10);
    private final long origin = System.nanoTime();
    private final ConcurrentLinkedQueue<String> events = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<CompletableFuture<Void>> closures = new ConcurrentLinkedQueue<>();
    private final List<Thread> users = new ArrayList<>();

    @Test
    void interruptingReadClosesTheChannelAndLetsTheQueuedUserProceed() throws Exception {
        probe(true);
    }

    @Test
    void interruptingAcquisitionLeavesTheActiveChannelReusable() throws Exception {
        probe(false);
    }

    private void probe(boolean cancelRead) throws Exception {
        var resources = new NioResources(1);
        var settings = new NettyHttpSettings(Duration.ofSeconds(5), Duration.ofSeconds(60), 1, 1);
        try (var transport = new TransportClient(resources, null,
                (loop, address, handler, timeout) -> track(resources.connect(loop, address, handler, timeout)),
                settings); var server = Loopback.listen()) {
            server.setSoTimeout((int) LIMIT.toMillis());
            var active = new User(transport, server, "/active");
            try (var socket = server.accept()) {
                receive(socket, "/active");
                var queued = new User(transport, server, "/queued");
                active.awaitBlocked();
                queued.awaitBlocked();

                // One event loop. Drain both acquisition commands before interrupting either owner.
                transport.nextLoop().submit(() -> {
                }).get(10, TimeUnit.SECONDS);
                assertEquals(1, closures.size());
                assertFalse(closures.element().isDone());

                if (cancelRead) {
                    cancelRead(server, socket, active, queued);
                } else {
                    cancelAcquisition(transport, server, socket, active, queued);
                }
                assertFalse(resources.terminated());
                mark("before-shutdown");
            }
        } finally {
            for (var user : users) {
                if (user.isAlive()) {
                    user.interrupt();
                }
            }
            for (var user : users) {
                assertTrue(user.join(LIMIT), user.getName());
            }
        }
        assertTrue(resources.terminated());
        assertTrue(closures.stream().allMatch(CompletableFuture::isDone));
        mark("group-terminated");
        System.out.println("cancelRead=" + cancelRead + " ns " + events);
    }

    private ChannelFuture track(ChannelFuture connection) {
        int id = closures.size() + 1;
        var closed = new CompletableFuture<Void>();
        closures.add(closed);
        connection.channel().closeFuture().addListener(done -> {
            mark("channel-" + id + "-closed");
            closed.complete(null);
        });
        return connection;
    }

    private void cancelRead(ServerSocket server, Socket socket, User active, User queued) throws Exception {
        active.cancel(TransportFailure.Phase.READ);
        closures.element().get(10, TimeUnit.SECONDS);
        assertEquals(-1, socket.getInputStream().read());
        mark("peer-eof");
        try (var replacement = server.accept()) {
            receive(replacement, "/queued");
            queued.succeed(replacement);
            assertEquals(2, closures.size());
        }
    }

    private void cancelAcquisition(TransportClient transport, ServerSocket server, Socket socket, User active,
            User queued)
            throws Exception {
        queued.cancel(TransportFailure.Phase.ACQUIRE);
        assertFalse(closures.element().isDone());
        active.succeed(socket);
        var next = OriginPoolLimitTest.exchange(transport, server, "/reuse");
        receive(socket, "/reuse");
        OriginPoolLimitTest.respond(socket);
        assertInstanceOf(ExchangeResult.Success.class,
                next.result().toCompletableFuture().get(10, TimeUnit.SECONDS));
        assertEquals(1, closures.size());
    }

    private void receive(Socket socket, String path) throws Exception {
        socket.setSoTimeout((int) LIMIT.toMillis());
        assertEquals("GET " + path + " HTTP/1.1", Loopback.request(socket).getFirst());
        mark(path + "-received");
    }

    private void mark(String event) {
        events.add(event + "=" + (System.nanoTime() - origin));
    }

    private final class User {
        private final CompletableFuture<ExchangeHandle> submitted = new CompletableFuture<>();
        private final CompletableFuture<String> result = new CompletableFuture<>();
        private final Thread thread;
        private final String path;

        User(TransportClient transport, ServerSocket server, String path) {
            this.path = path;
            var client = new HttpClient((request, context) -> {
                var handle = transport.exchange(request, context);
                submitted.complete(handle);
                return new ExchangeHandle(handle.result(), () -> {
                    mark(path + "-cancel-observed");
                    handle.cancel();
                });
            });
            int userId = users.size() + 1;
            thread = Thread.ofVirtual().name("http-probe" + path).start(() -> execute(client, server, userId));
            users.add(thread);
        }

        private void execute(HttpClient client, ServerSocket server, int userId) {
            var action = client.get(Loopback.uri(server, path)).send().asText();
            try {
                var outcome = action.evaluate(new UserContext(UUID.randomUUID(), "http", userId));
                assertEquals(ActionOutcome.Status.SUCCESS, outcome.status());
                assertEquals(200, outcome.value().status());
                result.complete(outcome.value().body());
            } catch (InterruptedException cancelled) {
                mark(path + "-wait-exit");
                if (Thread.currentThread().isInterrupted() && cancelled.getSuppressed().length == 0
                        && submitted.join().result().toCompletableFuture().isDone()) {
                    result.completeExceptionally(cancelled);
                } else {
                    result.completeExceptionally(new AssertionError("Invalid interrupt propagation", cancelled));
                }
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        }

        void awaitBlocked() throws Exception {
            var handle = submitted.get(10, TimeUnit.SECONDS);
            long start = System.nanoTime();
            while (thread.getState() != Thread.State.WAITING) {
                assertTrue(thread.isAlive() && System.nanoTime() - start < LIMIT.toNanos(), path);
                LockSupport.parkNanos(100_000);
            }
            assertFalse(handle.result().toCompletableFuture().isDone());
            mark(path + "-waiting");
        }

        void cancel(TransportFailure.Phase phase) throws Exception {
            mark(path + "-interrupt");
            thread.interrupt();
            assertTrue(thread.join(LIMIT), path);
            mark(path + "-joined");

            var failure = assertThrows(ExecutionException.class,
                    () -> result.get(10, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failure.getCause());

            var settled = submitted.join().result().toCompletableFuture().get(10, TimeUnit.SECONDS);
            var cancelled = assertInstanceOf(ExchangeResult.Failed.class, settled).failure();
            assertEquals(TransportFailure.Reason.CANCELLED, cancelled.reason());
            assertEquals(phase, cancelled.phase());
        }

        void succeed(Socket socket) throws Exception {
            Loopback.send(socket, "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nOK");
            assertEquals("OK", result.get(10, TimeUnit.SECONDS));
            assertTrue(thread.join(LIMIT), path);
            mark(path + "-joined");
        }
    }
}
