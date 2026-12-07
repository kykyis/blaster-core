package io.blaster.core.internal.measurement;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

import io.blaster.core.internal.execution.ActionObserver;
import io.blaster.core.run.result.HttpActionCounts;

/** Run-owned counts, ordered with action admission and finalization under the run state lock. */
public final class HttpMeasurements implements ActionObserver {
    private final Object lock;
    private final Map<String, Row> rows = new TreeMap<>();

    public HttpMeasurements(Object lock) {
        this.lock = lock;
    }

    @Override
    public Measurement start(String kind, String name) {
        if (!"http".equals(kind)) {
            return Measurement.NONE;
        }
        synchronized (lock) {
            var row = rows.computeIfAbsent(name, ignored -> new Row());
            row.started++;
            return new Call(row);
        }
    }

    public Map<String, HttpActionCounts> counts() {
        synchronized (lock) {
            Map<String, HttpActionCounts> counts = new TreeMap<>();
            rows.forEach((name, row) -> counts.put(name, row.counts()));
            return Map.copyOf(counts);
        }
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
                if (!attempted && !finished) {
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
                switch (status) {
                    case SUCCESS -> row.successes++;
                    case ERROR -> row.errors++;
                    case CANCELLED -> row.cancelled++;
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

        HttpActionCounts counts() {
            return new HttpActionCounts(started, attempts, successes, errors, cancelled, reasons);
        }
    }
}
