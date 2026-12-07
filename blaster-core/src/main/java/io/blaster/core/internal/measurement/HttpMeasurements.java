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

/** Run-owned counts, ordered with action admission and finalization under the run state lock. */
public final class HttpMeasurements implements ActionObserver {
    private final Object lock;
    private final BooleanSupplier withinWindow;
    private HttpMetricsSnapshot frozen;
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
        if (!"http".equals(kind)) {
            return Measurement.NONE;
        }
        synchronized (lock) {
            if (!accepting()) {
                return Measurement.NONE;
            }
            var row = rows.computeIfAbsent(name, ignored -> new Row());
            row.started++;
            return new Call(row);
        }
    }

    public HttpMetricsSnapshot freeze(Optional<Duration> duration) {
        synchronized (lock) {
            if (frozen == null) {
                Map<String, HttpActionCounts> actions = new TreeMap<>();
                var total = new Row();
                rows.forEach((name, row) -> {
                    actions.put(name, row.counts());
                    total.add(row);
                });
                frozen = new HttpMetricsSnapshot(actions, total.counts(), duration);
                rows.clear();
            }
            return frozen;
        }
    }

    private boolean accepting() {
        return frozen == null && withinWindow.getAsBoolean();
    }

    private final class Call implements Measurement {
        private final Row row;
        private boolean attempted;
        private boolean finished;

        private Call(Row row) {
            this.row = row;
        }

        @Override
        public void attempt() {
            synchronized (lock) {
                if (!attempted && !finished && accepting()) {
                    attempted = true;
                    row.attempts++;
                }
            }
        }

        @Override
        public void finish(Status status, String reason, long durationNanos) {
            synchronized (lock) {
                if (finished) {
                    throw new IllegalStateException("HTTP action was already finalized");
                }
                finished = true;
                if (!accepting()) {
                    return;
                }
                switch (status) {
                    case SUCCESS -> row.successes++;
                    case ERROR -> row.errors++;
                    case CANCELLED -> row.cancelled++;
                }
                if (status != Status.CANCELLED) {
                    row.latency.record(durationNanos);
                }
                if (status != Status.SUCCESS) {
                    row.reasons.merge(reason, 1L, Long::sum);
                }
            }
        }
    }

    private static final class Row {
        private long started;
        private long attempts;
        private long successes;
        private long errors;
        private long cancelled;
        private final Map<String, Long> reasons = new HashMap<>();
        private final LatencyAccumulator latency = new LatencyAccumulator();

        void add(Row row) {
            started += row.started;
            attempts += row.attempts;
            successes += row.successes;
            errors += row.errors;
            cancelled += row.cancelled;
            row.reasons.forEach((reason, count) -> reasons.merge(reason, count, Long::sum));
            latency.add(row.latency);
        }

        HttpActionCounts counts() {
            return new HttpActionCounts(started, attempts, successes, errors, cancelled, reasons, latency.snapshot());
        }
    }
}
