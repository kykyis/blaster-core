import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import io.blaster.core.internal.execution.ActionObserver.Measurement;
import io.blaster.core.internal.execution.ActionObserver.Status;
import io.blaster.core.internal.measurement.HttpMeasurements;
import io.blaster.core.run.result.HttpActionCounts;
import io.blaster.core.run.result.HttpMetricsSnapshot;
import io.blaster.core.run.result.LatencySummary;
import io.blaster.core.run.result.OperationCounts;
import io.blaster.core.run.result.OperationKey;

import org.HdrHistogram.Histogram;

/** Deterministic measurement replay. Run against separately built stock and candidate classes. */
public class Oracle {
    private static final long MAX_MICROS = 60_000_000;
    private static final Optional<Duration> WINDOW = Optional.of(Duration.ofSeconds(1));
    private static final String[] SCOPES = {"first", "second", "empty"};

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !(args[0].equals("A") || args[0].equals("B"))) {
            throw new IllegalArgumentException("Expected arm A or B");
        }

        replay(args[0]);
        boundary(args[0]);
        System.out.println("PASS " + args[0] + " deterministic replay and boundary");
    }

    private static void replay(String arm) throws Exception {
        var lock = new Object();
        var root = new HttpMeasurements(lock);
        var scopes = new HashMap<String, HttpMeasurements>();
        var expected = new HashMap<String, Map<OperationKey, Row>>();
        var global = new HashMap<OperationKey, Row>();
        var unscoped = new HashMap<OperationKey, Row>();
        var calls = new HashMap<Integer, Measurement>();

        for (String scope : SCOPES) {
            scopes.put(scope, new HttpMeasurements(lock));
            expected.put(scope, new HashMap<>());
        }

        for (Event event : events()) {
            var key = new OperationKey(event.kind(), event.name());
            var owner = event.scope() == null ? unscoped : expected.get(event.scope());

            if (event.phase() == Phase.START) {
                calls.put(event.id(), root.start(event.kind(), event.name(), scopes.get(event.scope())));
                global.computeIfAbsent(key, ignored -> new Row()).started++;
                owner.computeIfAbsent(key, ignored -> new Row()).started++;
                continue;
            }

            applyEvent(event, calls.get(event.id()), global.get(key), owner.get(key));
        }

        for (String scope : SCOPES) {
            checkBins(scopes.get(scope), expected.get(scope), scope);
        }
        checkBins(root, arm.equals("A") ? global : unscoped, "root");

        var snapshot = root.freeze(WINDOW);
        checkSnapshot(snapshot, root.operations(), global, "global");
        check(root.freeze(Optional.empty()) == snapshot, "global snapshot identity");
        check(root.operations() == root.operations(), "global operations identity");

        for (String scope : SCOPES) {
            var measurements = scopes.get(scope);
            var local = measurements.freeze(WINDOW);
            checkSnapshot(local, measurements.operations(), expected.get(scope), scope);
            check(measurements.freeze(Optional.empty()) == local, scope + " snapshot identity");
        }
    }

    private static void applyEvent(Event event, Measurement call, Row global, Row local) {
        if (event.phase() == Phase.ATTEMPT) {
            call.attempt();
            call.attempt();
            global.attempts++;
            local.attempts++;
            return;
        }

        check(call.finish(event.status(), event.reason(), event.nanos()), "finish accepted");
        try {
            call.finish(event.status(), event.reason(), event.nanos());
            throw new AssertionError("duplicate finish accepted");
        } catch (IllegalStateException expectedFailure) {
            // A finalized call cannot contribute twice.
        }

        global.finish(event.kind(), event);
        local.finish(event.kind(), event);
    }

    private static List<Event> events() {
        var events = new ArrayList<Event>();
        long[] micros = {0, 1, 1023, 1024, 2047, 2048, 2049, 4095, 4096,
                1_234_567, MAX_MICROS - 1, MAX_MICROS, MAX_MICROS + 1};
        int id = 0;

        for (int index = 0; index < 257; index++) {
            String scope = index % 17 == 0 ? null : index % 5 == 0 ? "second" : "first";
            String kind = index % 3 == 0 ? "http" : "database";
            String name = index % 11 == 0 ? "cold" : "shared";
            events.add(new Event(id, scope, kind, name, Phase.START, null, null, 0));
            if (index % 7 != 0) {
                events.add(new Event(id, scope, kind, name, Phase.ATTEMPT, null, null, 0));
            }

            if (index % 19 != 0) {
                Status status = statusFor(index);
                String reason = reasonFor(status, index);
                long nanos = micros[index % micros.length] * 1000 + index % 1000;
                events.add(new Event(id, scope, kind, name, Phase.FINISH, status, reason, nanos));
            }
            id++;
        }

        return events;
    }

    private static Status statusFor(int index) {
        if (index % 7 == 0) {
            return Status.CANCELLED;
        }

        return index % 4 == 0 ? Status.ERROR : Status.SUCCESS;
    }

    private static String reasonFor(Status status, int index) {
        if (status == Status.SUCCESS) {
            return null;
        }

        return index % 2 == 0 ? "TIMEOUT" : "custom";
    }

    private static void checkSnapshot(HttpMetricsSnapshot snapshot, Map<OperationKey, OperationCounts> operations,
            Map<OperationKey, Row> expected, String label) {
        var expectedOperations = new HashMap<OperationKey, OperationCounts>();
        var expectedHttp = new HashMap<String, HttpActionCounts>();
        var total = new Row();

        expected.forEach((key, row) -> {
            expectedOperations.put(key, row.operation());
            if (key.kind().equals("http")) {
                expectedHttp.put(key.name(), row.http());
                total.add(row);
            }
        });

        equal(operations, expectedOperations, label + " operations");
        equal(snapshot.actions(), expectedHttp, label + " HTTP rows");
        equal(snapshot.total(), total.http(), label + " HTTP total");
        equal(snapshot.windowDuration(), WINDOW, label + " window");
    }

    private static void checkBins(HttpMeasurements measurements, Map<OperationKey, Row> expected, String label)
            throws ReflectiveOperationException {
        var actual = new HashMap<OperationKey, Map<Long, Long>>();
        var http = (Map<?, ?>) field(measurements, "rows");
        var protocols = (Map<?, ?>) field(measurements, "protocols");

        for (var entry : http.entrySet()) {
            actual.put(new OperationKey("http", (String) entry.getKey()), bins(entry.getValue()));
        }
        for (var protocol : protocols.entrySet()) {
            var rows = (Map<?, ?>) protocol.getValue();
            for (var entry : rows.entrySet()) {
                actual.put(new OperationKey((String) protocol.getKey(), (String) entry.getKey()), bins(entry.getValue()));
            }
        }

        var expectedBins = new HashMap<OperationKey, Map<Long, Long>>();
        expected.forEach((key, row) -> expectedBins.put(key, row.bins));
        equal(actual, expectedBins, label + " histogram bins");
    }

    private static Map<Long, Long> bins(Object row) throws ReflectiveOperationException {
        var latency = field(row, "latency");
        var histogram = (Histogram) field(latency, "histogram");
        var bins = new TreeMap<Long, Long>();

        if (histogram != null) {
            for (var bucket : histogram.recordedValues()) {
                bins.put(bucket.getValueIteratedTo(), bucket.getCountAtValueIteratedTo());
            }
        }

        return bins;
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private static void boundary(String arm) throws Exception {
        var lock = new Object();
        var time = new AtomicLong();
        var root = new HttpMeasurements(lock, () -> time.get() < 10);
        var scope = new HttpMeasurements(lock);

        var before = root.start("http", "before", scope);
        var at = root.start("http", "at", scope);
        var late = root.start("http", "late", scope);
        before.attempt();
        at.attempt();
        late.attempt();

        time.set(9);
        check(before.finish(Status.SUCCESS, null, 1000), "before stop");

        var snapshot = freezeWithWriter(lock, time, root, at);

        time.set(11);
        check(!late.finish(Status.CANCELLED, "RUN_STOP", 3000), "after stop");
        root.start("http", "cleanup", scope).attempt();

        var expected = new HashMap<OperationKey, Row>();
        for (String name : List.of("before", "at", "late")) {
            var row = new Row();
            row.started = 1;
            row.attempts = 1;
            if (name.equals("before")) {
                row.finish("http", new Event(0, null, "http", name, Phase.FINISH, Status.SUCCESS, null, 1000));
            }
            expected.put(new OperationKey("http", name), row);
        }

        checkSnapshot(snapshot, root.operations(), expected, arm + " partial");
        check(root.freeze(Optional.empty()) == snapshot, "partial snapshot identity");
        var local = scope.freeze(WINDOW);
        checkSnapshot(local, scope.operations(), expected, arm + " partial scenario");
        check(scope.freeze(Optional.empty()) == local, "partial scenario identity");

        delayedBoundary(lock);
    }

    private static HttpMetricsSnapshot freezeWithWriter(Object lock, AtomicLong time, HttpMeasurements root,
            Measurement at) throws Exception {
        var entered = new CountDownLatch(1);
        var failure = new AtomicReference<Throwable>();
        var accepted = new AtomicReference<Boolean>();
        Thread writer;
        HttpMetricsSnapshot snapshot;

        synchronized (lock) {
            writer = Thread.ofPlatform().start(() -> {
                try {
                    entered.countDown();
                    accepted.set(at.finish(Status.ERROR, "TIMEOUT", 2000));
                } catch (Throwable problem) {
                    failure.set(problem);
                }
            });
            check(entered.await(5, TimeUnit.SECONDS), "writer entered");
            time.set(10);
            snapshot = root.freeze(WINDOW);
        }

        writer.join(Duration.ofSeconds(5));
        check(!writer.isAlive(), "writer exited");
        check(failure.get() == null, "writer failure: " + failure.get());
        equal(accepted.get(), false, "at stop");
        return snapshot;
    }

    private static void delayedBoundary(Object lock) {
        // Delayed timer delivery must still reject events at the deadline before freezing.
        var delayedTime = new AtomicLong(9);
        var delayed = new HttpMeasurements(lock, () -> delayedTime.get() < 10);
        var pending = delayed.start("http", "pending");
        pending.attempt();
        var unattempted = delayed.start("http", "unattempted");

        delayedTime.set(10);
        unattempted.attempt();
        check(!pending.finish(Status.SUCCESS, null, 1000), "delayed timer at stop");

        delayedTime.set(11);
        delayed.start("http", "after");

        var delayedSnapshot = delayed.freeze(WINDOW);
        equal(delayedSnapshot.total().unfinished(), 2L, "delayed unfinished");
        equal(delayedSnapshot.total().attempts(), 1L, "delayed attempts");
        equal(delayedSnapshot.actions().size(), 2, "delayed admission");
    }

    private enum Phase { START, ATTEMPT, FINISH }

    private record Event(int id, String scope, String kind, String name, Phase phase, Status status,
            String reason, long nanos) {
    }

    private static final class Row {
        private long started;
        private long attempts;
        private long successes;
        private long errors;
        private long cancelled;
        private long overflow;
        private final Map<String, Long> reasons = new HashMap<>();
        private final Map<Long, Long> bins = new TreeMap<>();

        void finish(String kind, Event event) {
            switch (event.status()) {
                case SUCCESS -> successes++;
                case ERROR -> errors++;
                case CANCELLED -> cancelled++;
            }

            if (event.status() != Status.SUCCESS) {
                String reason = event.reason();
                if (!kind.equals("http") && !reason.equals("TIMEOUT") && !reason.equals("RUN_STOP")) {
                    reason = "OTHER";
                }
                reasons.merge(reason, 1L, Long::sum);
            }

            if (event.status() != Status.CANCELLED) {
                long micros = event.nanos() / 1000;
                if (micros > MAX_MICROS) {
                    overflow++;
                } else {
                    int shift = Math.max(0, 63 - Long.numberOfLeadingZeros(micros) - 10);
                    long upper = micros | ((1L << shift) - 1);
                    bins.merge(upper, 1L, Long::sum);
                }
            }
        }

        void add(Row row) {
            started += row.started;
            attempts += row.attempts;
            successes += row.successes;
            errors += row.errors;
            cancelled += row.cancelled;
            overflow += row.overflow;
            row.reasons.forEach((key, count) -> reasons.merge(key, count, Long::sum));
            row.bins.forEach((key, count) -> bins.merge(key, count, Long::sum));
        }

        HttpActionCounts http() {
            return new HttpActionCounts(started, attempts, successes, errors, cancelled, reasons, latency());
        }

        OperationCounts operation() {
            return new OperationCounts(started, successes, errors, cancelled, reasons, latency());
        }

        LatencySummary latency() {
            long count = bins.values().stream().mapToLong(Long::longValue).sum();
            return new LatencySummary(count, overflow, percentile(50, count), percentile(95, count),
                    percentile(99, count));
        }

        LatencySummary.Percentile percentile(int percent, long count) {
            long total = count + overflow;
            if (total == 0) {
                return LatencySummary.Limit.EMPTY;
            }

            long rank = (total * percent + 99) / 100;
            if (rank > count) {
                return LatencySummary.Limit.ABOVE_RANGE;
            }

            long cumulative = 0;
            for (var entry : bins.entrySet()) {
                cumulative += entry.getValue();
                if (cumulative >= rank) {
                    return new LatencySummary.Value(Math.min(MAX_MICROS, entry.getKey()));
                }
            }

            throw new AssertionError("Missing percentile");
        }
    }

    private static void equal(Object actual, Object expected, String label) {
        if (!java.util.Objects.equals(actual, expected)) {
            throw new AssertionError(label + ": expected " + expected + ", got " + actual);
        }
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
    }
}
