package io.blaster.core.internal.measurement;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;

import io.blaster.core.internal.execution.ActionObserver;
import io.blaster.core.run.result.HttpActionCounts;
import io.blaster.core.run.result.HttpMetricsSnapshot;
import io.blaster.core.run.result.OperationCounts;
import io.blaster.core.run.result.OperationKey;

/** Run-owned counts, ordered with action admission and finalization under the run state lock. */
public final class HttpMeasurements implements ActionObserver {
    private final Object lock;
    private final BooleanSupplier withinWindow;
    private HttpMetricsSnapshot frozen;
    private Map<OperationKey, OperationCounts> operations;
    private final Map<String, Map<String, Row>> protocols = new HashMap<>();
    private final Map<String, Row> rows = new TreeMap<>();

    public HttpMeasurements(Object lock) {
        this(lock, () -> true);
    }

    public HttpMeasurements(Object lock, BooleanSupplier withinWindow) {
        this.lock = lock;
        this.withinWindow = withinWindow;
    }

    @Override
    public Measurement start(String kind, String name) {
        return start(kind, name, null);
    }

    /** The run and its scenario share the same lock and one window decision per phase. */
    public Measurement start(String kind, String name, HttpMeasurements scenario) {
        synchronized (lock) {
            if (!accepting()) {
                return Measurement.NONE;
            }

            var total = startRow(kind, name);
            var local = scenario == null ? null : scenario.startRow(kind, name);
            return new Call(total, local);
        }
    }

    private Row startRow(String kind, String name) {
        var row = "http".equals(kind)
                ? rows.computeIfAbsent(name, ignored -> new Row(true))
                : protocols.computeIfAbsent(kind, ignored -> new HashMap<>())
                        .computeIfAbsent(name, ignored -> new Row(false));
        row.started++;
        return row;
    }

    public HttpMetricsSnapshot freeze(Optional<Duration> duration) {
        synchronized (lock) {
            if (frozen == null) {
                Map<String, HttpActionCounts> actions = new TreeMap<>();
                var total = new Row(true);
                rows.forEach((name, row) -> {
                    actions.put(name, row.counts());
                    total.add(row);
                });
                frozen = new HttpMetricsSnapshot(actions, total.counts(), duration);
                operations = snapshotOperations();
                rows.clear();
                protocols.clear();
            }
            return frozen;
        }
    }

    public Map<OperationKey, OperationCounts> operations() {
        synchronized (lock) {
            if (operations == null) {
                throw new IllegalStateException("Freeze measurements before reading operations");
            }
            return operations;
        }
    }

    private Map<OperationKey, OperationCounts> snapshotOperations() {
        var http = frozen.operations();
        if (protocols.isEmpty()) {
            return http;
        }

        var result = new HashMap<>(http);
        protocols.forEach((kind, actions) -> actions
                .forEach((name, row) -> result.put(new OperationKey(kind, name), row.operationCounts())));
        return Map.copyOf(result);
    }

    private boolean accepting() {
        return frozen == null && withinWindow.getAsBoolean();
    }

    private final class Call implements Measurement {
        private final Row row;
        private final Row scenario;
        private boolean attempted;
        private boolean finished;

        private Call(Row row, Row scenario) {
            this.scenario = scenario;
            this.row = row;
        }

        @Override
        public void attempt() {
            synchronized (lock) {
                if (!attempted && !finished && accepting()) {
                    attempted = true;
                    row.attempts++;
                    if (scenario != null) {
                        scenario.attempts++;
                    }
                }
            }
        }

        @Override
        public boolean finish(Status status, String reason, long durationNanos) {
            synchronized (lock) {
                if (finished) {
                    throw new IllegalStateException("Protocol action was already finalized");
                }
                finished = true;
                if (!accepting()) {
                    return false;
                }

                row.finish(status, reason, durationNanos);
                if (scenario != null) {
                    scenario.finish(status, reason, durationNanos);
                }
                return true;
            }
        }
    }

    private static final class Row {
        private final boolean http;
        private long started;
        private long attempts;
        private long successes;
        private long errors;
        private long cancelled;
        private final Map<String, Long> reasons = new HashMap<>();
        private final LatencyAccumulator latency = new LatencyAccumulator();

        Row(boolean http) {
            this.http = http;
        }

        void finish(Status status, String reason, long durationNanos) {
            switch (status) {
                case SUCCESS -> successes++;
                case ERROR -> errors++;
                case CANCELLED -> cancelled++;
            }
            if (status != Status.CANCELLED) {
                latency.record(durationNanos);
            }
            if (status != Status.SUCCESS) {
                reasons.merge(http ? reason : OperationCounts.reasonCode(reason), 1L, Long::sum);
            }
        }

        void add(Row row) {
            started += row.started;
            attempts += row.attempts;
            successes += row.successes;
            errors += row.errors;
            cancelled += row.cancelled;
            row.reasons.forEach((reason, count) -> reasons.merge(reason, count, Long::sum));
            latency.add(row.latency);
        }

        OperationCounts operationCounts() {
            return new OperationCounts(started, successes, errors, cancelled, reasons, latency.snapshot());
        }

        HttpActionCounts counts() {
            return new HttpActionCounts(started, attempts, successes, errors, cancelled, reasons, latency.snapshot());
        }
    }
}
