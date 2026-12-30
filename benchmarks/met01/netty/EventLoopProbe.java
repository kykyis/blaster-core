package io.blaster.http.netty.internal.client;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import io.blaster.core.internal.execution.ActionObserver;
import io.blaster.core.internal.runtime.RunControl;
import io.blaster.http.netty.NettyHttpSettings;
import io.blaster.http.netty.internal.connection.NioResources;
import io.blaster.http.request.HttpRequestSpec;
import io.blaster.http.transport.AttemptCounter;
import io.blaster.http.transport.ExchangeContext;
import io.blaster.http.transport.ExchangeHandle;
import io.blaster.http.transport.ExchangeResult;
import io.blaster.http.transport.TransportFailure;
import io.netty.channel.EventLoop;

public final class EventLoopProbe {
    private EventLoopProbe() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].startsWith("cancel")) {
            runCancellationCells(args[0].equals("cancel-smoke") ? 1 : 5);
            return;
        }

        runSuccessCells(args.length > 0 ? 1 : 5);
    }

    private static void runSuccessCells(int trials) throws Exception {
        System.out.println("profile,loops,mode,trial,callback_ns,control_ns,timer_lag_ns,neighbor_ns,neighbor_same_loop,trial_start,trial_end");
        for (int loops : new int[] {1, 4}) {
            for (String profile : new String[] {"forced", "natural"}) {
                for (int trial = 0; trial < trials; trial++) {
                    for (boolean on : trial % 2 == 0 ? new boolean[] {false, true} : new boolean[] {true, false}) {
                        run(profile, loops, on, trial);
                    }
                }
            }
        }
    }

    private static void runCancellationCells(int trials) throws Exception {
        System.out.println("profile,loops,mode,trial,callback_ns,control_ns,timer_lag_ns,cancel_ns,neighbor_ns,neighbor_same_loop,attempts,requests,trial_start,trial_end");

        for (int loops : new int[] {1, 4}) {
            for (String profile : new String[] {"forced", "natural"}) {
                for (int trial = 0; trial < trials; trial++) {
                    for (boolean on : trial % 2 == 0 ? new boolean[] {false, true} : new boolean[] {true, false}) {
                        runCancellation(profile, loops, on, trial);
                    }
                }
            }
        }
    }

    private static void runCancellation(String profile, int loops, boolean on, int trial) throws Exception {
        var start = Instant.now();
        var control = new RunControl(UUID.randomUUID(), 8);
        control.openWindow();
        var observer = on ? control.actionObserver() : ActionObserver.NONE;
        var measurement = observer.start("http", "probe");

        var received = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        var locked = new CountDownLatch(1);
        var unlock = new CountDownLatch(1);

        var running = new AtomicBoolean(true);
        var callbackTime = new AtomicLong();
        var requests = new AtomicLong();

        var loopByPort = new ConcurrentHashMap<Integer, EventLoop>();
        var servers = new ArrayList<ServerSocket>();
        var peers = new ArrayList<Thread>();

        try (var resources = new NioResources(loops)) {
            var settings = new NettyHttpSettings(Duration.ofSeconds(2), Duration.ofSeconds(5), 4, 16);
            try (var client = new TransportClient(resources, null, (loop, address, handler, timeout) -> {
                loopByPort.put(address.getPort(), loop);
                return resources.connect(loop, address, handler, timeout);
            }, settings, Thread::startVirtualThread, false)) {
                startCancellationServers(servers, peers, received, release, requests);
                var state = new CancellationTrial(profile, loops, on, trial, start, control, observer, measurement,
                        received, release, entered, locked, unlock, running, callbackTime, requests, loopByPort,
                        servers);
                executeCancellation(client, state);
            } finally {
                release.countDown();
                closeServers(servers, peers);
            }
        }
    }

    private record CancellationTrial(String profile, int loops, boolean on, int number, Instant start,
            RunControl control, ActionObserver observer, ActionObserver.Measurement measurement, CountDownLatch received,
            CountDownLatch release, CountDownLatch entered, CountDownLatch locked, CountDownLatch unlock,
            AtomicBoolean running, AtomicLong callbackTime, AtomicLong requests,
            ConcurrentHashMap<Integer, EventLoop> loopsByPort, ArrayList<ServerSocket> servers) {
    }

    private static void executeCancellation(TransportClient client, CancellationTrial trial) throws Exception {
        var workers = startWorkers(trial.profile(), trial.control(), trial.observer(), trial.locked(), trial.unlock(),
                trial.running());
        try {
            measureCancellation(client, trial);
        } finally {
            trial.release().countDown();
            stopWorkers(trial.unlock(), trial.running(), workers);
        }
    }

    private static void measureCancellation(TransportClient client, CancellationTrial trial) throws Exception {
        var attempts = new AttemptCounter(() -> {
            long callbackStart = System.nanoTime();
            trial.entered().countDown();
            trial.measurement().attempt();
            trial.callbackTime().set(System.nanoTime() - callbackStart);
        });

        var context = new ExchangeContext(Optional.empty(), System::nanoTime, attempts);
        var first = client.exchange(HttpRequestSpec.get(uri(trial.servers().getFirst(), "/first")).build(), context);

        await(trial.entered());
        EventLoop firstLoop = trial.loopsByPort().get(trial.servers().getFirst().getLocalPort());
        if (firstLoop == null) {
            throw new AssertionError("Missing first loop");
        }

        var neighbors = startNeighbors(trial.profile(), trial.observer(), client, trial.servers());
        long cancelStart = System.nanoTime();
        var settled = first.result().thenApply(result -> new Cancellation(result, System.nanoTime()));
        first.cancel();

        var timing = measureLoop(firstLoop, trial.profile(), trial.unlock());
        var cancellation = settled.toCompletableFuture().get(5, TimeUnit.SECONDS);
        if (!(cancellation.result() instanceof ExchangeResult.Failed failed)
                || failed.failure().reason() != TransportFailure.Reason.CANCELLED) {
            throw new AssertionError("Unexpected cancellation result: " + cancellation.result());
        }

        await(trial.received());
        trial.measurement().finish(ActionObserver.Status.CANCELLED, null, cancellation.time() - cancelStart);
        long neighbor = awaitNeighbors(neighbors);
        int same = countSameLoop(firstLoop, trial.servers(), trial.loopsByPort());
        if (attempts.count() != 1 || trial.requests().get() != 4) {
            throw new AssertionError("Unexpected attempts or requests: " + attempts.count() + ", "
                    + trial.requests().get());
        }

        System.out.printf("%s,%d,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%s,%s%n", trial.profile(), trial.loops(),
                trial.on() ? "ON" : "OFF", trial.number(), trial.callbackTime().get(), timing.taskDelay(),
                timing.timerLag(), cancellation.time() - cancelStart, neighbor, same, attempts.count(),
                trial.requests().get(), trial.start(), Instant.now());
    }

    private record Cancellation(ExchangeResult result, long time) {
    }

    private static void startCancellationServers(ArrayList<ServerSocket> servers, ArrayList<Thread> peers,
            CountDownLatch received, CountDownLatch release, AtomicLong requests) throws Exception {
        for (int i = 0; i < 4; i++) {
            var server = listen();
            server.setSoTimeout(5000);
            servers.add(server);
            boolean hold = i == 0;
            peers.add(Thread.startVirtualThread(() -> serveCancellation(server, hold, received, release, requests)));
        }
    }

    private static void serveCancellation(ServerSocket server, boolean hold, CountDownLatch received,
            CountDownLatch release, AtomicLong requests) {
        try (var socket = server.accept()) {
            socket.setSoTimeout(5000);
            readRequest(socket);
            requests.incrementAndGet();

            if (hold) {
                received.countDown();
                await(release);
            } else {
                socket.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            }
        } catch (Exception error) {
            throw new RuntimeException(error);
        }
    }

    private static void run(String profile, int loops, boolean on, int trial) throws Exception {
        var trialStart = Instant.now();
        var control = new RunControl(UUID.randomUUID(), 8);
        control.openWindow();
        var observer = on ? control.actionObserver() : ActionObserver.NONE;
        var measurement = observer.start("http", "probe");

        var locked = new CountDownLatch(1);
        var unlock = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        var connected = new CountDownLatch(4);
        var callbackTime = new AtomicLong();
        var loopByPort = new ConcurrentHashMap<Integer, EventLoop>();
        var servers = new ArrayList<ServerSocket>();
        var peers = new ArrayList<Thread>();

        try (var resources = new NioResources(loops)) {
            var settings = new NettyHttpSettings(Duration.ofSeconds(2), Duration.ofSeconds(5), 4, 16);
            try (var client = new TransportClient(resources, null, (loop, address, handler, timeout) -> {
                loopByPort.put(address.getPort(), loop);
                connected.countDown();
                return resources.connect(loop, address, handler, timeout);
            }, settings, Thread::startVirtualThread, false)) {
                startServers(servers, peers);

                var running = new AtomicBoolean(true);
                var workers = startWorkers(profile, control, observer, locked, unlock, running);

                var state = new Trial(profile, loops, on, trial, trialStart, observer, measurement, unlock, entered,
                        connected, callbackTime, loopByPort, servers);
                try {
                    executeTrial(client, state);
                } finally {
                    stopWorkers(unlock, running, workers);
                }
            } finally {
                closeServers(servers, peers);
            }
        }
    }

    private record Trial(String profile, int loops, boolean on, int number, Instant start, ActionObserver observer,
            ActionObserver.Measurement measurement, CountDownLatch unlock, CountDownLatch entered,
            CountDownLatch connected, AtomicLong callbackTime, ConcurrentHashMap<Integer, EventLoop> loopsByPort,
            ArrayList<ServerSocket> servers) {
    }

    private static void executeTrial(TransportClient client, Trial trial) throws Exception {
        var attempts = new AttemptCounter(() -> {
            long start = System.nanoTime();
            trial.entered().countDown();
            trial.measurement().attempt();
            trial.callbackTime().set(System.nanoTime() - start);
        });

        var first = client.exchange(HttpRequestSpec.get(uri(trial.servers().getFirst(), "/first")).build(),
                new ExchangeContext(Optional.empty(), System::nanoTime, attempts));
        await(trial.entered());

        var neighbors = startNeighbors(trial.profile(), trial.observer(), client, trial.servers());
        EventLoop firstLoop = trial.loopsByPort().get(trial.servers().getFirst().getLocalPort());
        var timing = measureLoop(firstLoop, trial.profile(), trial.unlock());

        check(first);
        trial.measurement().finish(ActionObserver.Status.SUCCESS, null, 1);

        long neighbor = awaitNeighbors(neighbors);
        await(trial.connected());

        int same = countSameLoop(firstLoop, trial.servers(), trial.loopsByPort());
        if (attempts.count() != 1) {
            throw new AssertionError("Unexpected attempt count");
        }

        var end = Instant.now();
        System.out.printf("%s,%d,%s,%d,%d,%d,%d,%d,%d,%s,%s%n", trial.profile(), trial.loops(),
                trial.on() ? "ON" : "OFF", trial.number(), trial.callbackTime().get(), timing.taskDelay(),
                timing.timerLag(), neighbor, same, trial.start(), end);
    }

    private static void startServers(ArrayList<ServerSocket> servers, ArrayList<Thread> peers) throws Exception {
        for (int i = 0; i < 4; i++) {
            var server = listen();
            server.setSoTimeout(5000);
            servers.add(server);
            peers.add(Thread.startVirtualThread(() -> serve(server)));
        }
    }

    private static void stopWorkers(CountDownLatch unlock, AtomicBoolean running, ArrayList<Thread> workers)
            throws InterruptedException {
        unlock.countDown();
        running.set(false);

        for (var worker : workers) {
            worker.join(5000);
        }
    }

    private static void closeServers(ArrayList<ServerSocket> servers, ArrayList<Thread> peers) throws Exception {
        for (var server : servers) {
            server.close();
        }

        for (var peer : peers) {
            peer.join(5000);
        }
    }

    private record Neighbor(ExchangeHandle handle, CompletableFuture<Long> duration) {
    }

    private record LoopTiming(long taskDelay, long timerLag) {
    }

    private static ArrayList<Neighbor> startNeighbors(String profile, ActionObserver observer, TransportClient client,
            ArrayList<ServerSocket> servers) {
        var neighbors = new ArrayList<Neighbor>();

        for (int i = 1; i < servers.size(); i++) {
            long start = System.nanoTime();
            // Forced contention isolates propagation to an otherwise unmeasured neighbor.
            var call = profile.equals("natural") ? observer.start("http", "neighbor") : ActionObserver.Measurement.NONE;
            var context = new ExchangeContext(Optional.empty(), System::nanoTime, new AttemptCounter(call::attempt));
            var handle = client.exchange(HttpRequestSpec.get(uri(servers.get(i), "/neighbor")).build(), context);
            var duration = handle.result().thenApply(result -> {
                call.finish(ActionObserver.Status.SUCCESS, null, System.nanoTime() - start);
                return System.nanoTime() - start;
            }).toCompletableFuture();

            neighbors.add(new Neighbor(handle, duration));
        }

        return neighbors;
    }

    private static LoopTiming measureLoop(EventLoop loop, String profile, CountDownLatch unlock) throws Exception {
        if (loop == null) {
            throw new AssertionError("Missing first loop");
        }

        long submitted = System.nanoTime();
        var task = loop.submit(System::nanoTime);
        long due = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1);
        var timer = loop.schedule(System::nanoTime, 1, TimeUnit.MILLISECONDS);

        if (profile.equals("forced")) {
            Thread.sleep(30);
            unlock.countDown();
        }

        long taskDelay = task.get(5, TimeUnit.SECONDS) - submitted;
        long timerLag = Math.max(0, timer.get(5, TimeUnit.SECONDS) - due);
        return new LoopTiming(taskDelay, timerLag);
    }

    private static long awaitNeighbors(ArrayList<Neighbor> neighbors) throws Exception {
        long duration = 0;
        for (var neighbor : neighbors) {
            check(neighbor.handle());
            duration += neighbor.duration().get(5, TimeUnit.SECONDS);
        }

        return duration / neighbors.size();
    }

    private static int countSameLoop(EventLoop first, ArrayList<ServerSocket> servers,
            ConcurrentHashMap<Integer, EventLoop> loops) {
        int count = 0;
        for (int i = 1; i < servers.size(); i++) {
            if (loops.get(servers.get(i).getLocalPort()) == first) {
                count++;
            }
        }

        return count;
    }

    private static ArrayList<Thread> startWorkers(String profile, RunControl control, ActionObserver observer,
            CountDownLatch locked, CountDownLatch unlock, AtomicBoolean running) {
        var workers = new ArrayList<Thread>();

        if (profile.equals("forced")) {
            workers.add(Thread.ofPlatform().start(() -> {
                synchronized (control) {
                    locked.countDown();
                    await(unlock);
                }
            }));

            await(locked);
            return workers;
        }

        for (int i = 0; i < 4; i++) {
            workers.add(Thread.startVirtualThread(() -> observeContinuously(observer, running)));
        }

        return workers;
    }

    private static void observeContinuously(ActionObserver observer, AtomicBoolean running) {
        while (running.get()) {
            var call = observer.start("http", "probe");
            call.attempt();
            call.finish(ActionObserver.Status.SUCCESS, null, 1);
        }
    }

    static ServerSocket listen() throws Exception {
        return new ServerSocket(0, 32, InetAddress.getLoopbackAddress());
    }

    static URI uri(ServerSocket server, String path) {
        String host = server.getInetAddress().getHostAddress();

        if (host.contains(":")) {
            host = "[" + host + "]";
        }

        return URI.create("http://" + host + ":" + server.getLocalPort() + path);
    }

    static String readRequest(Socket socket) throws Exception {
        var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        String first = reader.readLine();
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
        }
        if (first == null || line == null) {
            throw new AssertionError("Incomplete HTTP request");
        }

        return first;
    }

    private static void serve(ServerSocket server) {
        try (var socket = server.accept()) {
            socket.setSoTimeout(5000);
            readRequest(socket);

            socket.getOutputStream().write(
                    "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        } catch (Exception error) {
            throw new RuntimeException(error);
        }
    }

    private static void check(ExchangeHandle handle) throws Exception {
        var result = handle.result().toCompletableFuture().get(5, TimeUnit.SECONDS);

        if (!(result instanceof ExchangeResult.Success)) {
            throw new AssertionError(result);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Latch timed out");
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }
}
