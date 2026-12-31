import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.ValueLayout;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.core.run.RunHandle;
import io.blaster.core.run.Runner;
import io.blaster.core.run.plan.HistorySettings;
import io.blaster.core.run.plan.IterationPolicy;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.RunSettings;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.result.OperationKey;
import io.blaster.core.run.result.RunOutcome;

import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import jdk.jfr.StackTrace;

/** Standalone cancellation experiment. Run in a separate JVM for each point. */
public class CancelProbe {
    @Name("blaster.ProbePhase")
    @StackTrace(false)
    static class Phase extends Event {
        String phase;
    }

    private static final AtomicInteger CALLBACKS = new AtomicInteger();
    private static final AtomicLong LAST_CALLBACK = new AtomicLong();
    private static final AtomicLong PEAK_HEAP = new AtomicLong();
    private static volatile boolean sampling = true;

    public static void main(String[] args) throws Throwable {
        int users = Integer.parseInt(args[0]);
        boolean late = Boolean.parseBoolean(args[1]);
        var entered = new CountDownLatch(users);
        var release = new CountDownLatch(1);
        var sampler = startSampler();

        try (var recording = new Recording()) {
            recording.enable("jdk.VirtualThreadStart");
            recording.enable("jdk.VirtualThreadEnd");
            recording.enable("blaster.CancellationPhase");
            recording.enable(Phase.class);
            recording.start();

            var scenario = new ScenarioPlan("cancel", context -> cancellationAction(entered, release, late));
            var settings = new RunSettings("cancel", users, users, IterationPolicy.ONCE, null,
                    Duration.ZERO, Duration.ofMillis(200), new HistorySettings(0, 0, false));
            var handle = new Runner().start(new RunPlan(List.of(scenario), settings));

            try {
                measure(handle, users, late, entered, release);
            } finally {
                release.countDown();
            }

            recording.stop();
            recording.dump(Path.of(args[2] + ".jfr"));
        } finally {
            sampling = false;
            sampler.join();
        }
    }

    private static Action<String> cancellationAction(CountDownLatch entered, CountDownLatch release, boolean late) {
        return Action.measuredProtocolAction("controlled", "wait", (user, invocation) ->
                waitForCancellation(entered, release, late));
    }

    private static ActionOutcome<String> waitForCancellation(CountDownLatch entered, CountDownLatch release,
            boolean late) throws InterruptedException {
        entered.countDown();

        try {
            release.await();
        } catch (InterruptedException interrupted) {
            CALLBACKS.incrementAndGet();
            LAST_CALLBACK.accumulateAndGet(System.nanoTime(), Math::max);

            if (!late) {
                throw interrupted;
            }

            awaitRelease(release);
        }

        return ActionOutcome.success("late");
    }

    private static void measure(RunHandle handle, int users, boolean late, CountDownLatch entered,
            CountDownLatch release) throws Throwable {
        require(entered.await(30, TimeUnit.SECONDS), "admission timeout");

        phase("stop");
        long stop = System.nanoTime();
        handle.stop();
        long stopReturn = System.nanoTime();
        phase("stopReturn");

        var result = handle.outcome().toCompletableFuture().get(30, TimeUnit.SECONDS);
        long published = System.nanoTime();
        phase("published");

        String frozen = result.toString();
        int beforeRelease = CALLBACKS.get();

        if (late) {
            require(result.status() == RunOutcome.Status.STOP_INCOMPLETE, "expected partial outcome");
            require(result.operations().get(new OperationKey("controlled", "wait")).unfinished() == users,
                    "unexpected unfinished count");
        }

        long released = System.nanoTime();
        phase("release");
        release.countDown();
        handle.cleanup().toCompletableFuture().get(30, TimeUnit.SECONDS);
        long cleaned = System.nanoTime();
        phase("cleanup");

        require(result == handle.outcome().toCompletableFuture().get(), "outcome identity changed");
        require(frozen.equals(result.toString()), "outcome changed after cleanup");
        require(CALLBACKS.get() == users, "missing callbacks");

        System.out.printf(Locale.ROOT,
                "users=%d late=%s status=%s window=%s callbacksBeforeRelease=%d callbacks=%d "
                        + "stopCallNs=%d lastCallbackNs=%d publicationNs=%d releaseNs=%d cleanupNs=%d "
                        + "peakHeapBytes=%d peakRssBytes=%d immutable=true%n",
                users, late, result.status(), result.window(), beforeRelease, CALLBACKS.get(),
                stopReturn - stop, LAST_CALLBACK.get() - stop, published - stop, released - stop,
                cleaned - stop, PEAK_HEAP.get(), peakRss());
    }

    private static void awaitRelease(CountDownLatch release) {
        while (true) {
            try {
                release.await();
                return;
            } catch (InterruptedException ignored) {
                // Keep the callback alive until the published partial outcome is observed.
            }
        }
    }

    private static Thread startSampler() {
        var memory = ManagementFactory.getMemoryMXBean();

        return Thread.ofPlatform().daemon().start(() -> sampleHeap(memory));
    }

    private static void sampleHeap(java.lang.management.MemoryMXBean memory) {
        while (sampling) {
            PEAK_HEAP.accumulateAndGet(memory.getHeapMemoryUsage().getUsed(), Math::max);

            try {
                Thread.sleep(2);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** macOS getrusage reports peak resident bytes in ru_maxrss at offset 32. */
    private static long peakRss() throws Throwable {
        var linker = Linker.nativeLinker();
        var getrusage = linker.downcallHandle(linker.defaultLookup().find("getrusage").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));

        try (var arena = Arena.ofConfined()) {
            var usage = arena.allocate(256, 8);
            int status = (int) getrusage.invokeExact(0, usage);
            require(status == 0, "getrusage failed");

            return usage.get(ValueLayout.JAVA_LONG, 32);
        }
    }

    private static void phase(String label) {
        var event = new Phase();
        event.phase = label;
        event.commit();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
