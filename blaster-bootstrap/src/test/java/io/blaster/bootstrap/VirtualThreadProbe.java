package io.blaster.bootstrap;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import jdk.jfr.Configuration;
import jdk.jfr.Recording;

/** Local controls for distinguishing cancellation delivery, wait exit and resource closure. */
final class VirtualThreadProbe {
    private static final Duration BUDGET = Duration.ofSeconds(10);

    enum Client {
        IMMEDIATE, HELD
    }

    record Sample(Client client, int owners, boolean cancelled, long start, long signal, long observed,
            long release, long exit, long close, int entered, int exited, int closed, int heldBeforeRelease,
            int remaining) {
    }

    private final long origin = System.nanoTime();
    private final Semaphore permits;
    private final CountDownLatch ready;
    private final CountDownLatch cancel = new CountDownLatch(1);
    private final CountDownLatch acknowledged = new CountDownLatch(1);
    private final CountDownLatch returned = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger entered = new AtomicInteger();
    private final AtomicInteger exited = new AtomicInteger();
    private final AtomicInteger closed = new AtomicInteger();
    private long start;
    private long observed = -1;
    private long exit;
    private long close;

    private VirtualThreadProbe(int owners) {
        permits = new Semaphore(owners);
        ready = new CountDownLatch(owners);
    }

    static Sample run(Client client, int owners, boolean cancelled) throws InterruptedException {
        return new VirtualThreadProbe(owners).measure(client, owners, cancelled);
    }

    private Sample measure(Client client, int owners, boolean cancelled) throws InterruptedException {
        var threads = new ArrayList<Thread>();
        long signal = -1;
        long released;
        int heldBeforeRelease;
        try {
            for (int i = 0; i < owners; i++) {
                boolean target = i == 0;
                threads.add(Thread.ofVirtual().name("probe-owner-" + i).start(() -> invoke(client, target, cancelled)));
            }
            await(ready, "entry");
            if (cancelled) {
                signal = elapsed();
                cancel.countDown();
                await(acknowledged, "cancel delivery");
                if (client == Client.IMMEDIATE) {
                    await(returned, "immediate return");
                }
            }
            heldBeforeRelease = owners - permits.availablePermits();
            released = elapsed();
        } finally {
            cancel.countDown();
            release.countDown();
            for (var thread : threads) {
                if (!thread.join(BUDGET)) {
                    throw new IllegalStateException("Still running: " + thread.getName());
                }
            }
        }
        return new Sample(client, owners, cancelled, start, signal, observed, released, exit, close,
                entered.get(), exited.get(), closed.get(), heldBeforeRelease, owners - permits.availablePermits());
    }

    private void invoke(Client client, boolean target, boolean cancelled) {
        permits.acquireUninterruptibly();
        if (target) {
            start = elapsed();
        }
        entered.incrementAndGet();
        ready.countDown();
        try {
            if (target && cancelled) {
                cancel.await();
                observed = elapsed();
                acknowledged.countDown();
            }
            if (!target || !cancelled || client == Client.HELD) {
                release.await();
            }
            exited.incrementAndGet();
            if (target) {
                exit = elapsed();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            permits.release();
            closed.incrementAndGet();
            if (target) {
                close = elapsed();
                returned.countDown();
            }
        }
    }

    private long elapsed() {
        return System.nanoTime() - origin;
    }

    private static void await(CountDownLatch latch, String phase) throws InterruptedException {
        if (!latch.await(BUDGET.toMillis(), TimeUnit.MILLISECONDS)) {
            throw new IllegalStateException("Timed out waiting for " + phase + " after " + BUDGET);
        }
    }

    public static void main(String[] args) throws Exception {
        Path directory = Files.createDirectory(Path.of(args[0]));
        var lines = new ArrayList<String>();
        lines.add("probe=1 client=controlled jdk=" + Runtime.version() + " os=" + System.getProperty("os.name")
                + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch")
                + " processors=" + Runtime.getRuntime().availableProcessors() + " phaseBudget=" + BUDGET
                + " unit=ns missing=-1 cancellation=latch");
        try (var recording = new Recording(Configuration.getConfiguration("profile"))) {
            for (var event : List.of("jdk.VirtualThreadStart", "jdk.VirtualThreadEnd", "jdk.VirtualThreadPinned",
                    "jdk.VirtualThreadSubmitFailed", "jdk.ThreadPark")) {
                recording.enable(event).withThreshold(Duration.ZERO);
            }
            recording.start();
            try {
                for (int owners : List.of(1, 2)) {
                    for (var client : Client.values()) {
                        for (boolean cancelled : List.of(false, true)) {
                            var sample = run(client, owners, cancelled);
                            lines.add(sample.toString());
                            if (sample.exited() != owners || sample.remaining() != 0) {
                                throw new IllegalStateException(sample.toString());
                            }
                        }
                    }
                }
            } finally {
                recording.stop();
                recording.dump(directory.resolve("probe.jfr"));
            }
        } finally {
            Files.write(directory.resolve("report.txt"), lines);
        }
    }
}
