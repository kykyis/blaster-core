import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

import io.blaster.core.internal.execution.ActionObserver;
import io.blaster.core.internal.execution.ActionObserver.Status;
import io.blaster.core.internal.measurement.HttpMeasurements;
import io.blaster.core.run.result.HttpMetricsSnapshot;

import org.HdrHistogram.Histogram;

/** Standalone allocation and retained-heap probe for either measurement implementation. */
public final class MemoryExperiment {
    private static final long DURATION = 2_345_000;
    private static final int SCENARIOS = Integer.getInteger("scenarios", 4);
    private static final int ACTIONS = 500_000;
    private static final com.sun.management.ThreadMXBean THREADS =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static volatile Object retained;
    private static volatile boolean sampling;

    private final Object lock = new Object();
    private final HttpMeasurements total = new HttpMeasurements(lock);
    private final HttpMeasurements[] scenarios = new HttpMeasurements[SCENARIOS];
    private final String[] names;

    private MemoryExperiment(int keys) {
        names = new String[keys];
        for (int i = 0; i < keys; i++) {
            names[i] = "operation-" + i;
        }
        // Scenario measurements use the same lock as the total during recording.
        for (int i = 0; i < SCENARIOS; i++) {
            scenarios[i] = new HttpMeasurements(lock);
        }
    }

    private void record(int scenario, int key, Status status) {
        var call = total.start("http", names[key], scenarios[scenario]);
        call.attempt();
        call.finish(status, status == Status.SUCCESS ? null : "TIMEOUT", DURATION);
    }

    private void fill(Status status, boolean lazy) {
        for (int scenario = 0; scenario < SCENARIOS; scenario++) {
            for (int key = 0; key < (lazy ? 1 : names.length); key++) {
                record(scenario, key, status == null ? mixedStatus(scenario + key) : status);
            }
        }
    }

    private void run(int actions, String distribution, Status status, boolean enabled) {
        for (int i = 0; i < actions; i++) {
            int key = switch (distribution) {
                case "hot" -> 0;
                case "uniform" -> (i / SCENARIOS) % names.length;
                case "skew" -> (i / SCENARIOS) % 10 == 0 ? (i / (10 * SCENARIOS)) % names.length : 0;
                default -> throw new IllegalArgumentException(distribution);
            };
            Status outcome = status == null ? mixedStatus(i) : status;
            if (enabled) {
                record(i % SCENARIOS, key, outcome);
            } else {
                var call = ActionObserver.NONE.start("http", names[key]);
                call.attempt();
                call.finish(outcome, outcome == Status.SUCCESS ? null : "TIMEOUT", DURATION);
            }
        }
    }

    private static Status mixedStatus(int index) {
        return switch (index % 10) {
            case 0 -> Status.CANCELLED;
            case 1 -> Status.ERROR;
            default -> Status.SUCCESS;
        };
    }

    private HttpMetricsSnapshot[] freeze() {
        var snapshots = new HttpMetricsSnapshot[SCENARIOS + 1];
        snapshots[SCENARIOS] = total.freeze(Optional.of(Duration.ofSeconds(1)));
        for (int i = 0; i < SCENARIOS; i++) {
            snapshots[i] = scenarios[i].freeze(Optional.of(Duration.ofSeconds(1)));
        }
        retained = snapshots;
        return snapshots;
    }

    private static void verify(HttpMetricsSnapshot[] snapshots) {
        long started = 0;
        long attempts = 0;
        long successes = 0;
        long errors = 0;
        long cancelled = 0;
        long latencySamples = 0;
        for (int i = 0; i < SCENARIOS; i++) {
            var row = snapshots[i].total();
            started += row.started();
            attempts += row.attempts();
            successes += row.successes();
            errors += row.errors();
            cancelled += row.cancelled();
            latencySamples += row.latency().count() + row.latency().overflow();
        }

        var total = snapshots[SCENARIOS].total();
        if (started != total.started() || attempts != total.attempts() || successes != total.successes()
                || errors != total.errors() || cancelled != total.cancelled()
                || latencySamples != total.latency().count() + total.latency().overflow()) {
            throw new IllegalStateException("Scenario and total counts differ");
        }
    }

    private static long allocated() {
        return THREADS.getCurrentThreadAllocatedBytes();
    }

    private static long heap() {
        var runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    private static long collectedHeap() throws InterruptedException {
        System.gc();
        Thread.sleep(250);
        return heap();
    }

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        int keys = Integer.parseInt(args[0]);
        String distribution = args[1];
        Status status = args[2].equals("MIXED") ? null : Status.valueOf(args[2]);
        boolean lazy = args.length > 3 && args[3].equals("lazy");

        // Warm the execution paths before taking allocation baselines.
        var warmup = new MemoryExperiment(1);
        warmup.run(100_000, "hot", Status.SUCCESS, true);
        warmup.run(100_000, "hot", Status.SUCCESS, false);
        warmup = null;

        var experiment = new MemoryExperiment(keys);
        retained = experiment;
        long baseline = collectedHeap();
        long start = allocated();
        experiment.fill(status, lazy);
        long firstBytes = allocated() - start;
        long firstHeap = collectedHeap();

        // Cancellation does not record latency. Populate histograms explicitly for retention.
        if (status == Status.CANCELLED) {
            experiment.fill(Status.SUCCESS, lazy);
        }
        long filledHeap = collectedHeap();

        start = allocated();
        long time = System.nanoTime();
        experiment.run(ACTIONS, distribution, status, false);
        long offTime = System.nanoTime() - time;
        long offBytes = allocated() - start;

        start = allocated();
        time = System.nanoTime();
        experiment.run(ACTIONS, distribution, status, true);
        long onTime = System.nanoTime() - time;
        long onBytes = allocated() - start;

        var freeze = experiment.measureFreeze();
        long frozenHeap = collectedHeap();
        retained = experiment;
        long cleanedHeap = collectedHeap();
        retained = null;
        experiment = null;
        long releasedHeap = collectedHeap();

        printResults(keys, distribution, args[2], lazy, baseline, firstHeap, filledHeap, frozenHeap,
                cleanedHeap, releasedHeap, firstBytes, offBytes, onBytes, offTime, onTime, freeze);
    }

    private record FreezeMeasurement(long bytes, long peak, long startingHeap, long nanos) {
    }

    private FreezeMeasurement measureFreeze() throws InterruptedException {
        long startingHeap = heap();
        var peak = new AtomicLong(startingHeap);
        sampling = true;
        var sampler = Thread.ofPlatform().daemon().start(() -> sampleHeap(peak));

        long start = allocated();
        long time = System.nanoTime();
        var snapshots = freeze();
        long nanos = System.nanoTime() - time;
        long freezeBytes = allocated() - start;

        sampling = false;
        sampler.join();
        verify(snapshots);

        return new FreezeMeasurement(freezeBytes, peak.get(), startingHeap, nanos);
    }

    private static void sampleHeap(AtomicLong peak) {
        while (sampling) {
            peak.accumulateAndGet(heap(), Math::max);
            LockSupport.parkNanos(1_000_000);
        }
    }

    private static void printResults(int keys, String distribution, String status, boolean lazy,
            long baseline, long firstHeap, long filledHeap, long frozenHeap, long cleanedHeap, long releasedHeap,
            long firstBytes, long offBytes, long onBytes, long offTime, long onTime, FreezeMeasurement freeze) {
        System.out.printf("keys=%d distribution=%s status=%s scenarios=%d actions=%d lazy=%s%n",
                keys, distribution, status, SCENARIOS, ACTIONS, lazy);
        System.out.printf("histogram_estimate_bytes=%d%n", new Histogram(60_000_000, 3).getEstimatedFootprintInBytes());
        System.out.printf("baseline_heap=%d first_heap=%d filled_heap=%d frozen_heap=%d cleaned_heap=%d released_heap=%d%n",
                baseline, firstHeap, filledHeap, frozenHeap, cleanedHeap, releasedHeap);
        System.out.printf("first_bytes=%d off_bytes_per_action=%.2f on_bytes_per_action=%.2f%n",
                firstBytes, (double) offBytes / ACTIONS, (double) onBytes / ACTIONS);
        System.out.printf("off_ns=%d on_ns=%d off_bytes_per_second=%.0f on_bytes_per_second=%.0f%n",
                offTime, onTime, offBytes * 1e9 / offTime, onBytes * 1e9 / onTime);
        System.out.printf("freeze_allocated_bytes=%d sampled_freeze_heap_peak=%d%n", freeze.bytes(), freeze.peak());
        System.out.printf("freeze_starting_heap=%d freeze_ns=%d sampled_freeze_heap_growth=%d%n",
                freeze.startingHeap(), freeze.nanos(), freeze.peak() - freeze.startingHeap());
    }
}
