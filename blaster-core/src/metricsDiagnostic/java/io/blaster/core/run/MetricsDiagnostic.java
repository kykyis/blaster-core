package io.blaster.core.run;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import io.blaster.api.action.Action;
import io.blaster.api.action.ActionOutcome;
import io.blaster.api.failure.Failure;
import io.blaster.core.internal.runtime.DiagnosticMeasurements;
import io.blaster.core.run.plan.ClosedProfile;
import io.blaster.core.run.plan.RunPlan;
import io.blaster.core.run.plan.ScenarioPlan;
import io.blaster.core.run.plan.ScenarioSchedule;
import io.blaster.core.run.result.RunOutcome;

import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;

/** Local MET-01 probe. All measurements and control data remain outside the product runtime. */
public final class MetricsDiagnostic {
    private static final long SECOND = 1_000_000_000L;
    private static final OperatingSystemMXBean OS = (OperatingSystemMXBean) ManagementFactory
            .getOperatingSystemMXBean();
    private static final ThreadMXBean THREADS = (ThreadMXBean) ManagementFactory.getThreadMXBean();

    private MetricsDiagnostic() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 8) {
            throw new IllegalArgumentException("Expected mode users durationMs keys scenarios workload rate warmupMs");
        }

        var settings = new Settings(args[0], Integer.parseInt(args[1]), Long.parseLong(args[2]),
                Integer.parseInt(args[3]), Integer.parseInt(args[4]), args[5], Long.parseLong(args[6]),
                Long.parseLong(args[7]));
        if (settings.warmupMs > 0) {
            run(new Settings(settings.mode, settings.users, settings.warmupMs, settings.keys, settings.scenarios,
                    settings.workload, settings.rate, 0));
        }

        var result = run(settings);
        long reportStart = System.currentTimeMillis();
        long reportStartNanos = System.nanoTime();
        String json = result.json(reportStart);
        long reportEnd = System.currentTimeMillis();
        long reportNs = System.nanoTime() - reportStartNanos;
        System.out.println(json + ",\"reportEndEpochMs\":" + reportEnd + ",\"reportNs\":" + reportNs + "}");
    }

    private record Settings(String mode, int users, long durationMs, int keys, int scenarios, String workload,
            long rate, long warmupMs) {
        Settings {
            if (!List.of("A", "B", "C").contains(mode) || users < 1 || durationMs < 1 || keys < 1
                    || scenarios < 1 || scenarios > users || !List.of("success", "mixed").contains(workload)
                    || rate < 0 || warmupMs < 0) {
                throw new IllegalArgumentException("Invalid diagnostic settings");
            }
        }
    }

    private static Result run(Settings settings) throws Exception {
        var probe = new Probe(settings);
        long heapBefore = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
        long cpu = OS.getProcessCpuTime();
        long allocated = THREADS.getTotalThreadAllocatedBytes();
        long gcCount = gc(false);
        long gcTime = gc(true);
        long startEpoch = System.currentTimeMillis();
        long start = System.nanoTime();

        RunOutcome outcome = settings.mode.equals("A") ? probe.direct() : probe.runner();
        long end = System.nanoTime();
        long endEpoch = System.currentTimeMillis();
        long usedCpu = OS.getProcessCpuTime() - cpu;
        long usedBytes = THREADS.getTotalThreadAllocatedBytes() - allocated;
        long collections = gc(false) - gcCount;
        long collectionTime = gc(true) - gcTime;
        long heapAfter = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();

        var counts = probe.verify(outcome);
        return new Result(settings, counts, end - start, usedCpu, usedBytes, collections, collectionTime,
                heapBefore, heapAfter, startEpoch, endEpoch, probe.freezeNs, probe.freezeEndEpoch);
    }

    private static long gc(boolean time) {
        return ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(collector -> time ? collector.getCollectionTime() : collector.getCollectionCount())
                .sum();
    }

    private static final class Probe implements DiagnosticMeasurements {
        private final Settings settings;
        private final ConcurrentLinkedQueue<Local> locals = new ConcurrentLinkedQueue<>();
        private final ThreadLocal<Local> local = ThreadLocal.withInitial(() -> {
            var value = new Local();
            locals.add(value);
            return value;
        });
        private volatile long freezeNs;
        private volatile long freezeEndEpoch;

        Probe(Settings settings) {
            this.settings = settings;
        }

        @Override
        public void action(long durationNanos) {
            local.get().actions.record(durationNanos);
        }

        @Override
        public void admission(long durationNanos) {
            local.get().admissions.record(durationNanos);
        }

        @Override
        public void freeze(long durationNanos, long endEpochMillis) {
            freezeNs = durationNanos;
            freezeEndEpoch = endEpochMillis;
        }

        private ActionOutcome<Boolean> body() {
            var state = local.get();
            state.calls++;
            boolean failed = settings.workload.equals("mixed") && (state.calls & 7) == 0;
            if (failed) {
                state.errors++;
                return ActionOutcome.failed(new Failure("CONTROLLED_ERROR", Failure.Phase.BODY, null));
            }
            state.successes++;
            return ActionOutcome.success(true);
        }

        @Override
        public boolean beforeIteration(long userId, long windowStart) throws InterruptedException {
            return pace(userId - 1, windowStart);
        }

        private boolean pace(long userIndex, long windowStart) throws InterruptedException {
            long horizon = TimeUnit.MILLISECONDS.toNanos(settings.durationMs);
            long now = System.nanoTime();
            if (settings.rate == 0) {
                if (now - windowStart >= horizon) {
                    return false;
                }

                local.get().offered++;
                return true;
            }

            var state = local.get();
            // Spread offered work across users. A late user keeps its original schedule.
            double sequence = (double) state.offered * settings.users + userIndex;
            long offset = (long) (sequence * SECOND / settings.rate);
            long due = windowStart + Math.min(offset, horizon);
            now = awaitDue(due);

            if (now - windowStart >= horizon || offset >= horizon) {
                return false;
            }

            if (now - due > SECOND * (double) settings.users / settings.rate) {
                state.late++;
            }
            state.offered++;
            return true;
        }

        private long awaitDue(long due) throws InterruptedException {
            long now;
            while ((now = System.nanoTime()) - due < 0) {
                LockSupport.parkNanos(due - now);
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
            }
            return now;
        }

        RunOutcome runner() throws Exception {
            var actions = new ArrayList<Action<Boolean>>();
            for (int i = 0; i < settings.keys; i++) {
                String name = "operation-" + i;
                actions.add(Action.measuredProtocolAction("http", name, (user, invocation) -> {
                    invocation.attempt().run();
                    return body();
                }));
            }

            var catalog = new ArrayList<ScenarioPlan>();
            var schedules = new ArrayList<ScenarioSchedule>();
            for (int i = 0; i < settings.scenarios; i++) {
                String id = "scenario-" + i;
                catalog.add(new ScenarioPlan(id, user -> {
                    int key = (int) (local.get().calls % settings.keys);
                    return actions.get(key);
                }));
                int users = settings.users / settings.scenarios + (i < settings.users % settings.scenarios ? 1 : 0);
                schedules.add(ScenarioSchedule.closed(id,
                        new ClosedProfile(users, users, Duration.ofMillis(settings.durationMs))));
            }

            var plan = RunPlan.scheduled(catalog, schedules, settings.users);
            var handle = new Runner(settings.mode.equals("C"), this).start(plan);
            var outcome = handle.outcome().toCompletableFuture().get(120, TimeUnit.SECONDS);
            handle.cleanup().toCompletableFuture().get(120, TimeUnit.SECONDS);
            return outcome;
        }

        RunOutcome direct() throws Exception {
            var start = new CountDownLatch(1);
            var failure = new AtomicReference<Throwable>();
            long[] startTime = new long[1];
            var threads = new ArrayList<Thread>();
            for (int i = 0; i < settings.users; i++) {
                final int index = i;
                threads.add(Thread.ofVirtual().start(() -> directUser(index, start, startTime, failure)));
            }

            startTime[0] = System.nanoTime();
            start.countDown();
            for (var thread : threads) {
                thread.join();
            }
            if (failure.get() != null) {
                throw new IllegalStateException("Direct workload failed", failure.get());
            }
            return null;
        }

        private void directUser(int index, CountDownLatch start, long[] startTime,
                AtomicReference<Throwable> failure) {
            try {
                start.await();
                while (pace(index, startTime[0])) {
                    long begin = System.nanoTime();
                    body();
                    action(System.nanoTime() - begin);
                }
            } catch (Throwable problem) {
                failure.compareAndSet(null, problem);
            }
        }

        Counts verify(RunOutcome outcome) {
            var counts = new Counts();
            for (var state : locals) {
                counts.calls += state.calls;
                counts.successes += state.successes;
                counts.errors += state.errors;
                counts.offered += state.offered;
                counts.late += state.late;
                counts.actions.add(state.actions);
                counts.admissions.add(state.admissions);
            }
            if (counts.calls != counts.successes + counts.errors || counts.actions.count != counts.calls
                    || counts.calls == 0) {
                throw new IllegalStateException("Independent counts do not agree");
            }
            if (outcome != null) {
                var actions = outcome.actionCounts();
                var iterations = outcome.iterationCounts();
                if (outcome.status() != RunOutcome.Status.COMPLETED || outcome.failure() != null
                        || !outcome.cleanupFailures().isEmpty() || actions.succeeded() != counts.successes
                        || actions.failed() != counts.errors || actions.cancelled() != 0
                        || !actions.equals(iterations)) {
                    throw new IllegalStateException("Runner counts do not agree: " + actions + ", " + iterations);
                }
                if (settings.mode.equals("C")) {
                    var total = outcome.httpMetrics().total();
                    if (total.started() != counts.calls || total.attempts() != counts.calls
                            || total.successes() != counts.successes || total.errors() != counts.errors
                            || total.cancelled() != 0
                            || total.latency().count() + total.latency().overflow() != counts.calls) {
                        throw new IllegalStateException("Protocol counts do not agree: " + total);
                    }
                    long scenarioCalls = outcome.scenarioMetrics().values().stream()
                            .mapToLong(row -> row.http().total().completed()).sum();
                    if (scenarioCalls != counts.calls) {
                        throw new IllegalStateException("Scenario counts do not agree: " + scenarioCalls);
                    }
                } else if (outcome.httpMetrics().total().started() != 0) {
                    throw new IllegalStateException("Protocol observer was not disabled");
                }
            }
            return counts;
        }
    }

    private static final class Local {
        final Histogram actions = new Histogram();
        final Histogram admissions = new Histogram();
        long calls;
        long successes;
        long errors;
        long offered;
        long late;
    }

    /** Bounded logarithmic histogram with sixteen buckets per power of two. */
    private static final class Histogram {
        private final long[] buckets = new long[1024];
        private long count;

        void record(long value) {
            value = Math.max(0, value);
            int shift = Math.max(0, 64 - Long.numberOfLeadingZeros(value) - 5);
            int index = shift * 16 + (int) (value >>> shift);
            buckets[index]++;
            count++;
        }

        void add(Histogram other) {
            for (int i = 0; i < buckets.length; i++) {
                buckets[i] += other.buckets[i];
            }
            count += other.count;
        }

        long percentile(double fraction) {
            if (count == 0) {
                return 0;
            }
            long rank = (long) Math.ceil(count * fraction);
            long seen = 0;
            for (int i = 0; i < buckets.length; i++) {
                seen += buckets[i];
                if (seen >= rank) {
                    int shift = Math.max(0, (i - 16) / 16);
                    long lower = (long) (i - shift * 16) << shift;
                    return lower + (1L << shift) - 1;
                }
            }
            throw new IllegalStateException("Invalid histogram");
        }
    }

    private static final class Counts {
        final Histogram actions = new Histogram();
        final Histogram admissions = new Histogram();
        long calls;
        long successes;
        long errors;
        long offered;
        long late;
    }

    private record Result(Settings settings, Counts counts, long elapsedNs, long processCpuNs, long allocatedBytes,
            long gcCount, long gcTimeMs, long heapBeforeBytes, long heapAfterBytes, long executionStartEpochMs,
            long executionEndEpochMs, long freezeNs, long freezeEndEpochMs) {
        String json(long reportStart) {
            long freezeStart = freezeEndEpochMs == 0 ? 0 : freezeEndEpochMs - TimeUnit.NANOSECONDS.toMillis(freezeNs);
            return String.format(Locale.ROOT,
                    "{\"mode\":\"%s\",\"users\":%d,\"durationMs\":%d,\"keys\":%d,\"scenarios\":%d,"
                            + "\"workload\":\"%s\",\"ratePerSecond\":%d,\"warmupMs\":%d,\"elapsedNs\":%d,"
                            + "\"actions\":%d,\"successes\":%d,\"errors\":%d,\"cancelled\":0,"
                            + "\"actionP50Ns\":%d,\"actionP95Ns\":%d,\"actionP99Ns\":%d,"
                            + "\"admissionP99Ns\":%d,\"admissionP999Ns\":%d,"
                            + "\"processCpuNs\":%d,\"allocatedBytes\":%d,\"gcCount\":%d,\"gcTimeMs\":%d,"
                            + "\"heapBeforeBytes\":%d,\"heapAfterBytes\":%d,"
                            + "\"executionStartEpochMs\":%d,\"executionEndEpochMs\":%d,"
                            + "\"freezeStartEpochMs\":%d,\"freezeEndEpochMs\":%d,\"freezeNs\":%d,"
                            + "\"reportStartEpochMs\":%d,\"offered\":%d,\"late\":%d,\"skipped\":%d",
                    settings.mode, settings.users, settings.durationMs, settings.keys, settings.scenarios,
                    settings.workload, settings.rate, settings.warmupMs, elapsedNs,
                    counts.calls, counts.successes, counts.errors, counts.actions.percentile(.50),
                    counts.actions.percentile(.95), counts.actions.percentile(.99), counts.admissions.percentile(.99),
                    counts.admissions.percentile(.999), processCpuNs, allocatedBytes, gcCount, gcTimeMs,
                    heapBeforeBytes, heapAfterBytes, executionStartEpochMs, executionEndEpochMs, freezeStart,
                    freezeEndEpochMs, freezeNs, reportStart, counts.offered, counts.late,
                    settings.rate == 0
                            ? 0
                            : Math.max(0,
                                    (long) Math.ceil(settings.rate * settings.durationMs / 1000.0) - counts.calls));
        }
    }
}
