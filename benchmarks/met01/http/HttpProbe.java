package io.blaster.benchmark.http;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.api.action.Chain;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.HistorySettings;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.RunOutcome;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.NettyHttpTransport;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.AttemptCounter;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;

public final class HttpProbe {
    private final int users;
    private final int warm;
    private final int perUser;
    private final long[][][] samples;
    private final int[] iteration;
    private final List<LinkedBlockingQueue<Boolean>> acknowledgements;
    private final HttpRequestSpec[] successes;
    private final HttpRequestSpec[] cancels;
    private final NettyHttpTransport transport;

    private HttpProbe(int users, int warm, int measured, String origin, NettyHttpTransport transport) {
        if (measured % users != 0) {
            throw new IllegalArgumentException("Measured count must be divisible by users");
        }

        this.users = users;
        this.warm = warm;
        this.perUser = measured / users;
        this.transport = transport;

        this.samples = new long[users][perUser][2];
        this.iteration = new int[users];
        this.successes = new HttpRequestSpec[users];
        this.cancels = new HttpRequestSpec[users];
        this.acknowledgements = java.util.stream.IntStream.range(0, users)
                .mapToObj(index -> new LinkedBlockingQueue<Boolean>()).toList();

        for (int id = 0; id < users; id++) {
            successes[id] = HttpRequestSpec.get(URI.create(origin + "/ok/" + id)).build();
            cancels[id] = HttpRequestSpec.get(URI.create(origin + "/cancel/" + id)).build();
        }
    }

    public static void main(String[] args) throws Exception {
        int users = Integer.parseInt(args[0]);
        int warm = Integer.parseInt(args[1]);
        int measured = Integer.parseInt(args[2]);

        try (var peer = new Peer(users, 2 * (users * warm + measured));
                var transport = new NettyHttpTransport(new NettyHttpSettings(
                        Duration.ofSeconds(2), Duration.ofSeconds(10), users, 128))) {
            var probe = new HttpProbe(users, warm, measured, peer.origin(), transport);

            peer.start(probe.acknowledgements);
            probe.execute();
            peer.stopAndVerify(warm + measured / users);
            probe.writeSamples(Path.of(args[3]));
            peer.writeJournal(Path.of(args[3] + ".journal"));

            System.out.println("PASS stock observer users=" + users + " warmPerUser=" + warm
                    + " measured=" + measured + " requests=" + peer.requests.get());
        }
    }

    private void execute() throws Exception {
        var success = Action.<Void>measuredProtocolAction("http", "success",
                (user, invocation) -> success(Math.toIntExact(user.vuId() - 1), invocation.attempt()));
        var cancel = Action.<Void>measuredProtocolAction("http", "cancel",
                (user, invocation) -> cancel(Math.toIntExact(user.vuId() - 1), invocation.attempt()));
        var chain = Chain.chain(success).then(cancel);
        var scenario = new ScenarioPlan("http", user -> chain);
        var settings = new RunSettings("http", users, users, new IterationPolicy(warm + perUser, null))
                .withHistory(new HistorySettings(0, 0, false));

        var handle = new Runner().start(new RunPlan(List.of(scenario), settings));
        var outcome = handle.outcome().toCompletableFuture().get(120, TimeUnit.SECONDS);

        handle.cleanup().toCompletableFuture().get(30, TimeUnit.SECONDS);
        if (outcome.status() != RunOutcome.Status.COMPLETED
                || outcome.actionCounts().succeeded() != 2L * users * (warm + perUser)) {
            throw new AssertionError("Run failed: " + outcome);
        }
    }

    private ActionOutcome<Void> success(int id, Runnable attempt) throws Exception {
        var context = new ExchangeContext(Optional.empty(), System::nanoTime, new AttemptCounter(attempt));
        long start = System.nanoTime();
        var result = transport.exchange(successes[id], context).result().toCompletableFuture().get(10, TimeUnit.SECONDS);
        long elapsed = System.nanoTime() - start;

        if (!(result instanceof ExchangeResult.Success) || context.attempts().count() != 1) {
            throw new AssertionError("Success: " + result);
        }

        int index = iteration[id] - warm;
        if (index >= 0) {
            samples[id][index][0] = elapsed;
        }

        return ActionOutcome.successWithoutValue();
    }

    private ActionOutcome<Void> cancel(int id, Runnable attempt) throws Exception {
        var context = new ExchangeContext(Optional.empty(), System::nanoTime, new AttemptCounter(attempt));
        var handle = transport.exchange(cancels[id], context);

        if (acknowledgements.get(id).poll(10, TimeUnit.SECONDS) == null) {
            throw new AssertionError("Request did not reach server");
        }

        long start = System.nanoTime();
        handle.cancel();
        var result = handle.result().toCompletableFuture().get(10, TimeUnit.SECONDS);
        long elapsed = System.nanoTime() - start;

        if (!(result instanceof ExchangeResult.Failed failed)
                || failed.failure().reason() != TransportFailure.Reason.CANCELLED
                || context.attempts().count() != 1) {
            throw new AssertionError("Cancel: " + result);
        }

        int index = iteration[id]++ - warm;
        if (index >= 0) {
            samples[id][index][1] = elapsed;
        }

        return ActionOutcome.successWithoutValue();
    }

    private void writeSamples(Path output) throws IOException {
        try (var writer = Files.newBufferedWriter(output)) {
            for (int id = 0; id < users; id++) {
                if (iteration[id] != warm + perUser) {
                    throw new AssertionError("Incomplete user " + id);
                }

                for (int i = 0; i < perUser; i++) {
                    writer.write(id + "," + i + "," + samples[id][i][0] + "," + samples[id][i][1] + "\n");
                }
            }
        }
    }

    private static final class Peer implements AutoCloseable {
        private final ServerSocket server;
        private final AtomicInteger requests = new AtomicInteger();
        private final AtomicIntegerArray journal;
        private final CountDownLatch responses;
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private List<LinkedBlockingQueue<Boolean>> acknowledgements;
        private Thread listener;

        private Peer(int users, int expectedRequests) throws IOException {
            server = new ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"));
            journal = new AtomicIntegerArray(2 * users);
            responses = new CountDownLatch(expectedRequests);
        }

        private String origin() {
            return "http://127.0.0.1:" + server.getLocalPort();
        }

        private void start(List<LinkedBlockingQueue<Boolean>> acknowledgements) {
            this.acknowledgements = acknowledgements;
            listener = Thread.startVirtualThread(this::accept);
        }

        private void accept() {
            try {
                while (!server.isClosed()) {
                    var socket = server.accept();
                    Thread.startVirtualThread(() -> respond(socket));
                }
            } catch (IOException error) {
                if (!server.isClosed()) {
                    failure.compareAndSet(null, error);
                }
            }
        }

        private void respond(Socket socket) {
            try (socket) {
                socket.setSoTimeout(10000);
                var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(),
                        StandardCharsets.ISO_8859_1));
                String request = readRequest(reader);
                requests.incrementAndGet();

                if (request.startsWith("GET /cancel/")) {
                    acknowledgeCancellation(request, reader);
                } else if (request.startsWith("GET /ok/")) {
                    sendSuccess(request, socket);
                } else {
                    throw new AssertionError(request);
                }
            } catch (Throwable error) {
                failure.compareAndSet(null, error);
            } finally {
                responses.countDown();
            }
        }

        private String readRequest(BufferedReader reader) throws IOException {
            String request = reader.readLine();

            if (request == null) {
                throw new AssertionError("Missing request");
            }

            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                // Consume request headers before acknowledging the request.
            }

            return request;
        }

        private void acknowledgeCancellation(String request, BufferedReader reader) throws IOException {
            int id = Integer.parseInt(request.split(" ")[1].substring(8));
            journal.incrementAndGet(2 * id + 1);
            acknowledgements.get(id).add(true);

            if (reader.read() != -1) {
                throw new AssertionError("Expected peer close");
            }
        }

        private void sendSuccess(String request, Socket socket) throws IOException {
            int id = Integer.parseInt(request.split(" ")[1].substring(4));
            journal.incrementAndGet(2 * id);
            socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n"
                    + "Connection: close\r\n\r\nOK").getBytes(StandardCharsets.ISO_8859_1));
            socket.getOutputStream().flush();
        }

        private void stopAndVerify(int perUser) throws Exception {
            server.close();
            listener.join(Duration.ofSeconds(10));

            if (!responses.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("Server handlers did not finish");
            }

            if (failure.get() != null || requests.get() != journal.length() * perUser) {
                throw new AssertionError("Server count " + requests.get(), failure.get());
            }

            for (int index = 0; index < journal.length(); index++) {
                if (journal.get(index) != perUser) {
                    throw new AssertionError("Server journal mismatch at " + index);
                }
            }
        }

        private void writeJournal(Path output) throws IOException {
            try (var writer = Files.newBufferedWriter(output)) {
                for (int id = 0; id < journal.length() / 2; id++) {
                    writer.write(id + "," + journal.get(2 * id) + "," + journal.get(2 * id + 1) + "\n");
                }
            }
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }
}
